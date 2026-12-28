// Schlaftimer wie Schlaftimer.kt der App: pausiert nach einer Zeit oder am Kapitelende. In den letzten
// 10 s sinkt die Lautstärke von 1 auf 0, dann kommt `aufStopp` und die Lautstärke geht zurück auf 1.
// Im Kapitelende-Modus gibt `positionGeaendert` den Takt vor; ein Sprung in ein anderes Kapitel
// verschiebt das Ziel auf dessen Ende.

export const SCHLAFTIMER_MINUTEN = [15, 30, 45, 60];

/** Letzte Millisekunden vor dem Stopp, in denen die Lautstärke von 1 auf 0 fällt. */
export const RAMPE_MS = 10_000;

const TAKT_MS = 250;

/** Läuft die Meldung über das Kapitelende hinaus, aber höchstens so weit, gilt es als natürlicher Durchlauf. */
const DURCHLAUF_S = 2;

export class Schlaftimer {
  /** Verbleibende Zeit bis zum Stopp; null ohne Timer (oder solange das Kapitelende noch nicht gemeldet ist). */
  restMs: number | null = null;
  /** Der Timer wartet auf das Kapitelende. */
  kapitelendeAktiv = false;
  /** Ein Timer ist scharf (Minuten oder Kapitelende). */
  aktiv = false;
  /** Wird nach jeder Änderung von `restMs`, `aktiv` oder `kapitelendeAktiv` gerufen. */
  beiAenderung: () => void = () => {};

  private gedaempft = false;
  private takt: ReturnType<typeof setInterval> | undefined;
  private kapitelEnde = 0;

  constructor(
    private readonly aufStopp: () => void,
    private readonly lautstaerke: (wert: number) => void,
    /** Millisekunden, monoton. */
    private readonly uhr: () => number = () => performance.now(),
  ) {}

  /** Stoppt nach `n` Minuten. */
  minuten(n: number): void {
    this.zuruecksetzen();
    const ende = this.uhr() + n * 60_000;
    this.restMs = n * 60_000;
    this.aktiv = true;
    this.takt = setInterval(() => {
      const rest = ende - this.uhr();
      if (rest <= 0) {
        this.abschliessen();
        return;
      }
      this.restMs = rest;
      this.rampe(rest);
      this.beiAenderung();
    }, TAKT_MS);
    this.beiAenderung();
  }

  /** Stoppt am Ende des Kapitels, das bei `ende` (Buchzeit in Sekunden) aufhört. */
  kapitelende(ende: number): void {
    this.zuruecksetzen();
    this.kapitelEnde = ende;
    this.kapitelendeAktiv = true;
    this.aktiv = true;
    this.beiAenderung();
  }

  /** Bricht ab und stellt die Lautstärke wieder her. */
  aus(): void {
    this.zuruecksetzen();
    this.beiAenderung();
  }

  /** Neue Abspielposition samt Ende des dort laufenden Kapitels; nur im Kapitelende-Modus von Belang. */
  positionGeaendert(sekunden: number, kapitelEnde: number): void {
    if (!this.kapitelendeAktiv) return;
    if (kapitelEnde !== this.kapitelEnde) {
      const ueberschritten = sekunden - this.kapitelEnde;
      if (ueberschritten >= 0 && ueberschritten <= DURCHLAUF_S) {
        // Die Wiedergabe ist gerade ins nächste Kapitel gelaufen: Ziel erreicht.
        this.abschliessen();
        return;
      }
      // Gesprungen: das Ziel ist das Ende des neuen Kapitels.
      this.kapitelEnde = kapitelEnde;
    }
    const rest = Math.trunc((this.kapitelEnde - sekunden) * 1000);
    if (rest <= 0) {
      this.abschliessen();
      return;
    }
    this.restMs = rest;
    this.rampe(rest);
    this.beiAenderung();
  }

  private rampe(restMs: number) {
    if (restMs < RAMPE_MS) {
      this.gedaempft = true;
      this.lautstaerke(restMs / RAMPE_MS);
    } else if (this.gedaempft) {
      // Aus der Rampe herausgesprungen.
      this.gedaempft = false;
      this.lautstaerke(1);
    }
  }

  private abschliessen() {
    this.lautstaerke(0);
    this.aufStopp();
    this.lautstaerke(1);
    this.gedaempft = false;
    this.leeren();
    this.beiAenderung();
  }

  /** Verwirft den Timer und holt eine gedämpfte Lautstärke zurück. */
  private zuruecksetzen() {
    if (this.gedaempft) {
      this.gedaempft = false;
      this.lautstaerke(1);
    }
    this.leeren();
  }

  private leeren() {
    clearInterval(this.takt);
    this.takt = undefined;
    this.aktiv = false;
    this.kapitelendeAktiv = false;
    this.restMs = null;
  }
}
