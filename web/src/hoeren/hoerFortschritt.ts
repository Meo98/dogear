// Wann die Hörposition zum Server geht, wie HoerFortschritt.kt der App (Werte 1:1): alle 15 s während
// der Wiedergabe, sofort bei Pause, Sprung, Ende und Beenden, aber nie in den ersten 5 s nach dem Start
// (eine frische Wiedergabe meldet anfangs Positionen, die noch nicht stimmen).
// Anders als in der App gibt es keinen Zähler für ausdrückliche Sprünge: das Web speichert nur online,
// es gibt keinen Offline-Abgleich, der sie bräuchte.
import type { Fortschritt, FortschrittSetzen } from '../lib/api/modelle';

/** Abstand der Speicherungen während der Wiedergabe. */
export const SPEICHER_ABSTAND_MS = 15000;

/** Schutzzeit nach dem Start eines Hörbuchs, in der nie gespeichert wird. */
export const START_SCHUTZ_MS = 5000;

/** So knapp vor dem Ende gilt ein fertig gehörtes Buch als «am Schluss» und beginnt von vorn (wie ABS). */
export const SCHLUSS_S = 10;

/** Nach so langer Pause fragt ▶ zuerst den Server, ob anderswo weitergehört wurde. */
export const PAUSE_PRUEFEN_AB_MS = 60000;

/** Mehr als so viel muss der fremde Stand abweichen, damit dorthin gesprungen wird. */
export const FREMD_ABWEICHUNG_S = 5;

/**
 * Startposition aus dem Server-Stand: von vorn nur, wenn das Buch fertig ist und am Schluss steht;
 * sonst an der gespeicherten Position (auch bei von Hand als fertig markierten Büchern).
 */
export function startSekunden(stand: Fortschritt | null, dauer: number): number {
  const s = stand?.sekunden;
  if (s == null) return 0;
  return stand!.fertig && s >= dauer - SCHLUSS_S ? 0 : s;
}

/**
 * Wurde anderswo weitergehört? Liefert die Position des Server-Stands, wenn er um mehr als 5 s von
 * `zuletztGespeichertSek` (letzter eigener Save bzw. Ladestand) UND von `lokal` abweicht; sonst null.
 * Der Zeitstempel zählt bewusst nicht (Uhrabweichung). Anderswo fertig gehört zählt nicht.
 */
export function fremdeSekunden(
  server: Fortschritt | null,
  zuletztGespeichertSek: number | null,
  lokal: number,
): number | null {
  const s = server?.sekunden;
  if (s == null || server!.fertig) return null;
  if (Math.abs(s - lokal) <= FREMD_ABWEICHUNG_S) return null;
  if (zuletztGespeichertSek != null && Math.abs(s - zuletztGespeichertSek) <= FREMD_ABWEICHUNG_S) return null;
  return s;
}

/** `fertig` nur, wenn die letzte Spur zu Ende gespielt hat. */
interface Stand {
  sekunden: number;
  dauer: number;
  fertig: boolean;
}

const gleich = (a: Stand | null, b: Stand) =>
  a !== null && a.sekunden === b.sekunden && a.dauer === b.dauer && a.fertig === b.fertig;

/**
 * Speicherer für ein geladenes Hörbuch. `speichern` darf scheitern: dann versucht es der nächste
 * Anlass nochmals. Gespeichert wird immer der neueste Stand, nie zwei Aufrufe gleichzeitig.
 */
export class HoerFortschritt {
  /** Sekunden des neuesten Stands, den dieser Tab kennt: Ladestand, letzter Save oder übernommener fremder Stand. */
  zuletztGespeichertSek: number | null;

  private readonly start: number;
  private letzterAnlass: number;
  private aktuell: Stand | null = null;
  private gespeichert: Stand | null = null;
  private kette: Promise<void> = Promise.resolve();

  constructor(
    private readonly speichern: (f: FortschrittSetzen, o?: { keepalive?: boolean }) => Promise<void>,
    private readonly uhr: () => number,
    startSekunden?: number,
  ) {
    this.zuletztGespeichertSek = startSekunden ?? null;
    this.start = uhr();
    this.letzterAnlass = this.start;
  }

  /** Neue Abspielposition (Buchzeit); während der Wiedergabe (`laeuft`) wird alle 15 s gespeichert. */
  position(sekunden: number, dauer: number, laeuft = true): void {
    if (dauer <= 0 || Number.isNaN(sekunden)) return;
    this.aktuell = { sekunden: Math.min(Math.max(sekunden, 0), dauer), dauer, fertig: false };
    if (laeuft && this.uhr() - this.letzterAnlass >= SPEICHER_ABSTAND_MS) void this.jetzt(false);
  }

  /** Wiedergabe angehalten. */
  pause(): void {
    void this.jetzt(false);
  }

  /** Letzte Spur zu Ende gespielt: als fertig speichern (nur hier geht fertig: true mit). */
  ende(dauer: number): void {
    if (dauer <= 0) return;
    this.aktuell = { sekunden: dauer, dauer, fertig: true };
    void this.jetzt(false);
  }

  /**
   * Gesprungen (Kapitel, ±30 s, Regler) von `von` nach `nach` (Buchzeit): sofort speichern. Die beiden
   * Zeiten braucht nur die App (weiter Sprung zurück = ausdrücklich, für den Offline-Abgleich).
   */
  sprung(von: number, nach: number): void {
    void this.jetzt(false);
  }

  /** Spieler schliesst oder die Seite geht zu; `keepalive` lässt den Aufruf das Schliessen überleben. */
  beenden(keepalive = true): Promise<void> {
    return this.jetzt(keepalive);
  }

  /** Ein fremder Server-Stand bei `sekunden` wurde übernommen. */
  standUebernommen(sekunden: number): void {
    this.zuletztGespeichertSek = sekunden;
  }

  /** Wartet, bis alle bisher angestossenen Speicherungen durch sind. */
  abwarten(): Promise<void> {
    return this.kette;
  }

  private jetzt(keepalive: boolean): Promise<void> {
    const t = this.uhr();
    if (t - this.start < START_SCHUTZ_MS) return this.kette;
    this.letzterAnlass = t;
    this.kette = this.kette.then(async () => {
      const stand = this.aktuell;
      if (stand === null || gleich(this.gespeichert, stand)) return;
      try {
        await this.speichern(alsAnfrage(stand), { keepalive });
      } catch {
        return; // Netz weg oder Serverfehler: der nächste Anlass versucht es nochmals.
      }
      this.gespeichert = stand;
      this.zuletztGespeichertSek = stand.sekunden;
    });
    return this.kette;
  }
}

/** Nie fertig: false (ABS setzte ein fertiges Buch sonst auf 0 zurück), nie ein Locator. */
function alsAnfrage(s: Stand): FortschrittSetzen {
  return {
    anteil: Math.min(Math.max(s.sekunden / s.dauer, 0), 1),
    locator: null,
    fertig: s.fertig ? true : null,
    sekunden: s.sekunden,
    dauer: s.dauer,
  };
}
