// Speichert den Fortschritt eines Buchs: nach 2 s Ruhe, sofort beim Verlassen der Seite (keepalive).
// Fehlgeschlagene Stände bleiben in sessionStorage offen und gehen beim nächsten Anlass bzw. nach der
// Anmeldung (`nachreichen`) nochmals zum Server – aber nur, wenn der Server noch dort steht, wo ihn
// dieser Tab zuletzt gesehen hat; sonst hat ein anderes Gerät weitergelesen und der alte Stand verfällt.
import { api } from '../lib/api/api';
import type { Fortschritt, FortschrittSetzen } from '../lib/api/modelle';

/** Nach so langer Zeit im Hintergrund fragt der Leser zuerst den Server (wie PAUSE_PRUEFEN_AB_MS der App). */
export const PAUSE_PRUEFEN_AB_MS = 60_000;

/** Hörbuch: mehr als so viel muss der fremde Stand abweichen (wie FREMD_ABWEICHUNG_S der App). */
const FREMD_ABWEICHUNG_S = 5;

/** E-Book/Comic ohne bekannte Stelle: so viel Anteil muss der fremde Stand abweichen (wie ANTEIL_SCHWELLE der App). */
const ANTEIL_SCHWELLE = 0.0001;

const PRAEFIX = 'liber.offen.';

/**
 * Offener Stand in sessionStorage; das Konto verhindert, dass er nach einem Kontowechsel mitgeht.
 * `gesehen` ist der zuletzt bekannte Server-Stand (null: der Server hatte keinen).
 */
interface Offen {
  konto: string | null;
  stand: FortschrittSetzen;
  gesehen: Stelle | null;
}

/** Vergleichbare Stelle eines Stands (Server- oder eigener); fertig: false zählt wie null. */
interface Stelle {
  anteil: number;
  locator: string | null;
  sekunden: number | null;
  fertig: true | null;
}

const stelle = (f: Fortschritt | FortschrittSetzen): Stelle => ({
  anteil: f.anteil,
  locator: f.locator,
  sekunden: f.sekunden ?? null,
  fertig: f.fertig === true ? true : null,
});

const gleich = (a: Stelle | null, b: Stelle) =>
  a !== null && a.locator === b.locator && a.sekunden === b.sekunden && a.anteil === b.anteil && a.fertig === b.fertig;

/**
 * Steht der Server noch an der gesehenen Stelle? Nach Inhalt wie `pruefeFremd`: Locator gleich, ohne
 * Locator (Hörbuch, «von vorn») Sekunden und Anteil. `fertig` zählt nicht, ABS hält es fest.
 */
function unveraendert(gesehen: Stelle | null, server: Stelle | null): boolean {
  if (gesehen === null || server === null) return gesehen === server;
  if (gesehen.locator !== null || server.locator !== null) return gesehen.locator === server.locator;
  return (gesehen.sekunden ?? 0) === (server.sekunden ?? 0) && Math.abs(gesehen.anteil - server.anteil) <= ANTEIL_SCHWELLE;
}

/** sessionStorage kann voll oder gesperrt sein; dann bleibt der Stand nur im Speicher offen. */
function ablegen(k: string, wert: string | null) {
  try {
    if (wert === null) sessionStorage.removeItem(k);
    else sessionStorage.setItem(k, wert);
  } catch {
    // nichts zu tun
  }
}

/**
 * Speicherer für ein geöffnetes Buch.
 *
 * `opts.start` ist der Stand, mit dem das Buch geöffnet wurde (Server-Stand oder Anfang). Eine Meldung
 * derselben Stelle schreibt nichts. Leser melden erst nach dem ersten Sprung an die Startstelle, sonst
 * würde die Anfangsposition (Seite 0) den gespeicherten Stand überschreiben.
 */
export class Speicherer {
  /** Angemeldetes Konto; setzt die Sitzung. */
  static konto: string | null = null;

  /**
   * Sendet die offenen Stände des angemeldeten Kontos (nach dem Anmelden). Vorher wird der Server-Stand
   * geholt: Ist er nicht mehr der gesehene, wird der offene Stand verworfen; scheitert das Laden, bleibt
   * er offen.
   */
  static async nachreichen(): Promise<void> {
    let schluessel: string[];
    try {
      schluessel = Object.keys(sessionStorage).filter((k) => k.startsWith(PRAEFIX));
    } catch {
      return;
    }
    for (const k of schluessel) {
      let roh: string | null;
      let offen: Offen;
      try {
        roh = sessionStorage.getItem(k);
        offen = JSON.parse(roh ?? '') as Offen;
      } catch {
        ablegen(k, null);
        continue;
      }
      if (offen.konto !== Speicherer.konto) continue;
      const buchId = k.slice(PRAEFIX.length);
      let server: Fortschritt | null;
      try {
        server = await api.fortschritt(buchId);
      } catch {
        continue; // bleibt offen; beim nächsten Anlass nochmals
      }
      if (!unveraendert(offen.gesehen ?? null, server && stelle(server))) {
        // Anderswo weitergelesen: der alte Stand darf den neueren nicht überschreiben.
        try {
          if (sessionStorage.getItem(k) === roh) sessionStorage.removeItem(k);
        } catch {
          // nichts zu tun
        }
        continue;
      }
      try {
        await api.fortschrittSetzen(buchId, offen.stand);
      } catch {
        continue; // bleibt offen; beim nächsten Anlass nochmals
      }
      // Nur entfernen, wenn inzwischen kein neuerer Stand hinterlegt wurde.
      try {
        if (sessionStorage.getItem(k) === roh) sessionStorage.removeItem(k);
      } catch {
        // nichts zu tun
      }
    }
  }

  private readonly verzoegerungMs: number;
  private readonly jetzt: () => number;
  private timer: ReturnType<typeof setTimeout> | undefined;
  /** Neuester gemeldeter, noch nicht gespeicherter Stand. */
  private offen: FortschrittSetzen | null = null;
  /** Zuletzt gespeicherte Stelle (anfangs: Startstand). */
  private gespeichert: Stelle | null;
  /** Zuletzt vom Server gesehene Stelle (Startstand oder letzte Prüfung). */
  private serverGesehen: Stelle | null;
  /** Wo der Server zuletzt bekanntermassen steht: gesehen oder seither selbst gespeichert. */
  private serverZuletzt: Stelle | null;
  private verborgenSeit: number | null = null;
  /** Speicherungen laufen nacheinander, nie zwei gleichzeitig. */
  private kette: Promise<void> = Promise.resolve();

  private readonly beiPagehide = () => void this.sofort({ keepalive: true });
  private readonly beiSichtbarkeit = () => {
    if (document.visibilityState === 'hidden') {
      this.verborgenSeit = this.jetzt();
      void this.sofort({ keepalive: true });
    }
  };

  constructor(
    private readonly buchId: string,
    opts: { verzoegerungMs?: number; jetzt?: () => number; start?: Fortschritt | FortschrittSetzen } = {},
  ) {
    this.verzoegerungMs = opts.verzoegerungMs ?? 2000;
    this.jetzt = opts.jetzt ?? Date.now;
    this.gespeichert = opts.start ? stelle(opts.start) : null;
    this.serverGesehen = this.gespeichert;
    this.serverZuletzt = this.gespeichert;
    window.addEventListener('pagehide', this.beiPagehide);
    document.addEventListener('visibilitychange', this.beiSichtbarkeit);
  }

  /** Neuer Stand; gespeichert wird nach `verzoegerungMs` Ruhe. */
  melden(f: FortschrittSetzen): void {
    this.offen = f;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.sofort(), this.verzoegerungMs);
  }

  /** Speichert den offenen Stand jetzt. Wird nie abgelehnt. */
  sofort(o: { keepalive?: boolean } = {}): Promise<void> {
    clearTimeout(this.timer);
    this.timer = undefined;
    this.kette = this.kette.then(() => this.speichern(o.keepalive ?? false)).catch(() => {});
    return this.kette;
  }

  /** Leser schliesst: Listener weg, offener Stand geht noch mit. */
  beenden(): Promise<void> {
    window.removeEventListener('pagehide', this.beiPagehide);
    document.removeEventListener('visibilitychange', this.beiSichtbarkeit);
    return this.offen ? this.sofort({ keepalive: true }) : this.kette;
  }

  /**
   * War der Tab länger als PAUSE_PRUEFEN_AB_MS verborgen, holt er den Server-Stand und liefert ihn, wenn
   * anderswo weitergelesen wurde; sonst null. Entschieden wird nur nach Inhalt, nie nach Zeitstempel
   * (Browser- und Server-Uhr können abweichen), wie `fremdeSekunden` der App:
   * - Hörbuch: mehr als 5 s weg von der eigenen und der zuletzt gespeicherten Stelle, nicht fertig.
   * - E-Book/Comic: Locator anders als zuletzt vom Server gesehen und als zuletzt gesendet; ohne
   *   beides zählt die Abweichung des Anteils von `lokalAnteil`.
   * Ein einmal gesehener Server-Stand wird nicht nochmals angeboten.
   */
  async pruefeFremd(lokalAnteil: number): Promise<Fortschritt | null> {
    const seit = this.verborgenSeit;
    this.verborgenSeit = null;
    if (seit === null || this.jetzt() - seit <= PAUSE_PRUEFEN_AB_MS) return null;
    let server: Fortschritt | null;
    try {
      server = await api.fortschritt(this.buchId);
    } catch {
      return null;
    }
    if (server === null) {
      this.serverZuletzt = null;
      return null;
    }
    const gesehen = this.serverGesehen;
    this.serverGesehen = stelle(server);
    this.serverZuletzt = this.serverGesehen;
    if (server.sekunden != null) {
      if (server.fertig) return null;
      const weit = (s: number | null | undefined) => s == null || Math.abs(server.sekunden! - s) > FREMD_ABWEICHUNG_S;
      const lokal = this.offen?.sekunden ?? this.gespeichert?.sekunden;
      return weit(lokal) && weit(this.gespeichert?.sekunden) && weit(gesehen?.sekunden) ? server : null;
    }
    const bekannt = [gesehen, this.gespeichert].filter((x): x is Stelle => x !== null);
    if (bekannt.length > 0) return bekannt.every((b) => b.locator !== server.locator) ? server : null;
    return Math.abs(server.anteil - lokalAnteil) > ANTEIL_SCHWELLE ? server : null;
  }

  private get schluessel() {
    return PRAEFIX + this.buchId;
  }

  private async speichern(keepalive: boolean): Promise<void> {
    const f = this.offen;
    if (f === null) return;
    // «Von vorn» geht immer; sonst nichts senden, was schon so gespeichert ist.
    if (!f.vonVorn && gleich(this.gespeichert, stelle(f))) {
      this.offen = null;
      ablegen(this.schluessel, null);
      return;
    }
    try {
      await api.fortschrittSetzen(this.buchId, f, { keepalive });
    } catch {
      // Netz weg, Serverfehler oder abgelaufen: offen lassen, der nächste Anlass versucht es nochmals.
      const offen: Offen = { konto: Speicherer.konto, stand: f, gesehen: this.serverZuletzt };
      ablegen(this.schluessel, JSON.stringify(offen));
      return;
    }
    this.gespeichert = stelle(f);
    this.serverZuletzt = this.gespeichert;
    // Während des Aufrufs kann ein neuerer Stand gemeldet worden sein; der bleibt offen.
    if (this.offen === f) {
      this.offen = null;
      ablegen(this.schluessel, null);
    }
  }
}
