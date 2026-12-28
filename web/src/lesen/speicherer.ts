// Speichert den Fortschritt eines Buchs: nach 2 s Ruhe, sofort beim Verlassen der Seite (keepalive).
// Fehlgeschlagene Stände bleiben in sessionStorage offen und gehen beim nächsten Anlass bzw. nach der
// Anmeldung (`nachreichen`) nochmals zum Server.
import { api } from '../lib/api/api';
import type { Fortschritt, FortschrittSetzen } from '../lib/api/modelle';

/** Nach so langer Zeit im Hintergrund fragt der Leser zuerst den Server (wie PAUSE_PRUEFEN_AB_MS der App). */
export const PAUSE_PRUEFEN_AB_MS = 60_000;

/** Hörbuch: mehr als so viel muss der fremde Stand abweichen (wie FREMD_ABWEICHUNG_S der App). */
const FREMD_ABWEICHUNG_S = 5;

/** E-Book/Comic: so viel Anteil muss der fremde Stand abweichen (wie ANTEIL_SCHWELLE der App). */
const ANTEIL_SCHWELLE = 0.0001;

const PRAEFIX = 'liber.offen.';

/** Offener Stand in sessionStorage; das Konto verhindert, dass er nach einem Kontowechsel mitgeht. */
interface Offen {
  konto: string | null;
  stand: FortschrittSetzen;
}

const gleich = (a: FortschrittSetzen | null, b: FortschrittSetzen) =>
  a !== null &&
  !b.vonVorn &&
  a.locator === b.locator &&
  (a.sekunden ?? null) === (b.sekunden ?? null) &&
  a.anteil === b.anteil &&
  (a.fertig ?? null) === (b.fertig ?? null);

export class Speicherer {
  /** Angemeldetes Konto; setzt die Sitzung. */
  static konto: string | null = null;

  /** Sendet alle offenen Stände des angemeldeten Kontos (nach dem Anmelden). */
  static async nachreichen(): Promise<void> {
    const schluessel = Object.keys(sessionStorage).filter((k) => k.startsWith(PRAEFIX));
    for (const k of schluessel) {
      let offen: Offen;
      try {
        offen = JSON.parse(sessionStorage.getItem(k) ?? '') as Offen;
      } catch {
        sessionStorage.removeItem(k);
        continue;
      }
      if (offen.konto !== Speicherer.konto) continue;
      try {
        await api.fortschrittSetzen(k.slice(PRAEFIX.length), offen.stand);
        // Nur entfernen, wenn inzwischen kein neuerer Stand hinterlegt wurde.
        if (sessionStorage.getItem(k) === JSON.stringify(offen)) sessionStorage.removeItem(k);
      } catch {
        // Bleibt offen; beim nächsten Anlass nochmals.
      }
    }
  }

  private readonly verzoegerungMs: number;
  private readonly jetzt: () => number;
  private timer: ReturnType<typeof setTimeout> | undefined;
  /** Neuester gemeldeter, noch nicht gespeicherter Stand. */
  private offen: FortschrittSetzen | null = null;
  /** Zuletzt erfolgreich gespeicherter Stand. */
  private gespeichert: FortschrittSetzen | null = null;
  /** Zeit des letzten eigenen Saves (anfangs: Öffnen des Buchs). */
  private gespeichertUm: number;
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
    opts: { verzoegerungMs?: number; jetzt?: () => number } = {},
  ) {
    this.verzoegerungMs = opts.verzoegerungMs ?? 2000;
    this.jetzt = opts.jetzt ?? Date.now;
    this.gespeichertUm = this.jetzt();
    window.addEventListener('pagehide', this.beiPagehide);
    document.addEventListener('visibilitychange', this.beiSichtbarkeit);
  }

  /** Neuer Stand; gespeichert wird nach `verzoegerungMs` Ruhe. */
  melden(f: FortschrittSetzen): void {
    this.offen = f;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.sofort(), this.verzoegerungMs);
  }

  /** Speichert den offenen Stand jetzt. */
  sofort(o: { keepalive?: boolean } = {}): Promise<void> {
    clearTimeout(this.timer);
    this.timer = undefined;
    this.kette = this.kette.then(() => this.speichern(o.keepalive ?? false));
    return this.kette;
  }

  /** Leser schliesst: Listener weg, offener Stand geht noch mit. */
  beenden(): Promise<void> {
    window.removeEventListener('pagehide', this.beiPagehide);
    document.removeEventListener('visibilitychange', this.beiSichtbarkeit);
    return this.offen ? this.sofort({ keepalive: true }) : this.kette;
  }

  /**
   * War der Tab länger als PAUSE_PRUEFEN_AB_MS verborgen, holt er den Server-Stand. Liefert ihn, wenn
   * er jünger als der eigene letzte Save ist und an einer anderen Stelle steht; sonst null.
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
    if (server === null || server.aktualisiert <= this.gespeichertUm) return null;
    const eigen = this.offen ?? this.gespeichert;
    if (server.sekunden != null) {
      // Wie die App: anderswo fertig gehört springt nicht, kleine Abweichungen auch nicht.
      if (server.fertig) return null;
      const s = eigen?.sekunden;
      return s == null || Math.abs(server.sekunden - s) > FREMD_ABWEICHUNG_S ? server : null;
    }
    if (eigen) return server.locator !== eigen.locator ? server : null;
    return Math.abs(server.anteil - lokalAnteil) > ANTEIL_SCHWELLE ? server : null;
  }

  private get schluessel() {
    return PRAEFIX + this.buchId;
  }

  private async speichern(keepalive: boolean): Promise<void> {
    const f = this.offen;
    if (f === null) return;
    if (gleich(this.gespeichert, f)) {
      this.offen = null;
      sessionStorage.removeItem(this.schluessel);
      return;
    }
    try {
      await api.fortschrittSetzen(this.buchId, f, { keepalive });
    } catch {
      // Netz weg, Serverfehler oder abgelaufen: offen lassen, der nächste Anlass versucht es nochmals.
      const offen: Offen = { konto: Speicherer.konto, stand: f };
      sessionStorage.setItem(this.schluessel, JSON.stringify(offen));
      return;
    }
    this.gespeichert = f;
    this.gespeichertUm = this.jetzt();
    // Während des Aufrufs kann ein neuerer Stand gemeldet worden sein; der bleibt offen.
    if (this.offen === f) {
      this.offen = null;
      sessionStorage.removeItem(this.schluessel);
    }
  }
}
