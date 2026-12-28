// Globaler Hörbuch-Spieler: ein einziges Audio-Element ausserhalb des Routers, damit die Wiedergabe beim
// Navigieren weiterläuft. Gegenstück zu WiedergabeDienst.kt der App: die Spuren eines Buchs bilden eine
// Zeitachse, am Spurende geht es mit der nächsten weiter, und nur das Ende der letzten Spur gilt als
// fertig gehört. Die Spuren kommen über /api/buch/{id}/spur/{n} mit dem Sitzungscookie (kein Token in URLs).
import { api } from '../lib/api/api';
import type { HoerbuchInhalt, Kapitel } from '../lib/api/modelle';
import { meldung } from '../lib/ui/Meldung.svelte';
import { HoerFortschritt, PAUSE_PRUEFEN_AB_MS, fremdeSekunden, startSekunden } from './hoerFortschritt';
import * as mediaSession from './mediaSession';
import { Schlaftimer } from './schlaftimer';
import { dauerVon, gesamtVon, kapitelBei, spurBei } from './zeitachse';

/** Wählbare Tempi wie TEMPI der App. */
export const TEMPI = [0.75, 1, 1.25, 1.5, 1.75, 2];

const SPRUNG_S = 30;

/** Höchstens so lange verzögert die Server-Abfrage ▶ nach einer langen Pause. */
const STAND_PRUEFEN_MS = 3000;

/** «Zurück» kurz nach dem Kapitelanfang geht zum vorigen Kapitel, sonst an den Anfang (wie in der App). */
const KAPITEL_ANFANG_S = 3;

/** Kanal, über den andere Tabs vom Zurücksetzen oder Löschen eines Buchs erfahren (C11). */
const KANAL = 'liber.wiedergabe';

type Nachricht = { art: 'verwerfen'; buchId: string };

/** Was der Spieler vom Audio-Element braucht (in Tests eine Attrappe). */
export interface Medium extends EventTarget {
  src: string;
  currentTime: number;
  readonly paused: boolean;
  readonly ended: boolean;
  readonly error: MediaError | null;
  playbackRate: number;
  defaultPlaybackRate: number;
  preservesPitch: boolean;
  volume: number;
  play(): Promise<void>;
  pause(): void;
  load(): void;
  removeAttribute(name: string): void;
}

/** Das geladene Buch. `zielOffset`: Position in der Spur, die nach dem Laden der Metadaten gesetzt wird. */
interface Geladen {
  id: string;
  inhalt: HoerbuchInhalt;
  dauer: number;
  fortschritt: HoerFortschritt;
  spur: number;
  zielOffset: number | null;
}

const fehlerText = (e: unknown, sonst: string) => (e instanceof Error && e.message ? e.message : sonst);

export class Spieler {
  // Anzeige-Zustand (reaktiv).
  buchId = $state<string | null>(null);
  titel = $state('');
  autor = $state<string | null>(null);
  inhalt = $state<HoerbuchInhalt | null>(null);
  laedt = $state(false);
  laeuft = $state(false);
  /** Buchzeit in Sekunden. */
  sekunden = $state(0);
  tempoWert = $state(1);
  fehler = $state<string | null>(null);
  schlafRestMs = $state<number | null>(null);
  schlafKapitelende = $state(false);
  schlafAktiv = $state(false);

  readonly dauer = $derived(this.inhalt ? dauerVon(this.inhalt.spuren) || this.inhalt.dauer : 0);
  readonly kapitelJetzt = $derived<Kapitel | null>(this.inhalt ? kapitelBei(this.inhalt.kapitel, this.sekunden) : null);
  readonly kapitelIndex = $derived(this.inhalt && this.kapitelJetzt ? this.inhalt.kapitel.indexOf(this.kapitelJetzt) : -1);

  private readonly neuesMedium: () => Medium;
  private readonly uhr: () => number;
  private m: Medium | null = null;
  private buch: Geladen | null = null;
  private auftrag = 0;
  /** Seit wann angehalten (Uhr des Spielers); null = spielt oder frisch geladen. */
  private pausiertSeit: number | null = null;
  private prueft = false;
  /** Letzte Spur zu Ende gespielt. */
  private amEnde = false;
  private kanal: BroadcastChannel | null = null;
  private readonly schlaf: Schlaftimer;

  constructor(o: { medium?: () => Medium; uhr?: () => number } = {}) {
    this.neuesMedium = o.medium ?? (() => new Audio());
    this.uhr = o.uhr ?? (() => performance.now());
    this.schlaf = new Schlaftimer(
      () => this.pause(),
      (v) => {
        if (this.m) this.m.volume = v;
      },
    );
    this.schlaf.beiAenderung = () => {
      this.schlafRestMs = this.schlaf.restMs;
      this.schlafKapitelende = this.schlaf.kapitelendeAktiv;
      this.schlafAktiv = this.schlaf.aktiv;
    };
  }

  /**
   * Lädt das Hörbuch und spielt ab der gespeicherten Stelle; ist es schon geladen, nur ▶. Ist der
   * Fortschritt nicht lesbar, startet nichts (sonst begänne es bei 0 und überschriebe den Stand).
   */
  async starten(buchId: string): Promise<void> {
    if (this.buch?.id === buchId) {
      await this.abspielen();
      return;
    }
    if (this.laedt && this.buchId === buchId) return;
    void this.beenden();
    const nr = ++this.auftrag;
    this.buchId = buchId;
    this.laedt = true;
    this.fehler = null;
    this.kanalOeffnen();

    const stand = api.fortschritt(buchId).then(
      (s) => ({ ok: true as const, s }),
      () => ({ ok: false as const }),
    );
    let inhalt: HoerbuchInhalt;
    let titel: string;
    let autor: string | null;
    try {
      const [h, d] = await Promise.all([api.hoerbuch(buchId), api.buch(buchId)]);
      inhalt = h;
      titel = d.kurz.titel;
      autor = d.kurz.autor;
    } catch (e) {
      if (nr === this.auftrag) this.ladefehler(fehlerText(e, 'Laden fehlgeschlagen'));
      return;
    }
    const s = await stand;
    if (nr !== this.auftrag) return;
    this.titel = titel;
    this.autor = autor;
    if (!s.ok) {
      this.ladefehler('Fortschritt konnte nicht geladen werden');
      return;
    }
    if (inhalt.spuren.length === 0) {
      this.ladefehler('Keine Audiodateien');
      return;
    }
    const dauer = dauerVon(inhalt.spuren) || inhalt.dauer;
    const start = startSekunden(s.s, dauer);
    const b: Geladen = {
      id: buchId,
      inhalt,
      dauer,
      fortschritt: new HoerFortschritt((f, o) => api.fortschrittSetzen(buchId, f, o), this.uhr, start),
      spur: 0,
      zielOffset: null,
    };
    this.buch = b;
    this.inhalt = inhalt;
    this.sekunden = start;
    this.laedt = false;
    this.amEnde = false;
    this.pausiertSeit = null;
    mediaSession.einrichten(this, { titel, autor, cover: api.coverUrl(buchId) });
    const { index, offset } = spurBei(inhalt.spuren, start);
    this.ladeSpur(b, index, offset, true);
    this.positionMelden();
  }

  /** ▶. Nach mehr als 60 s Pause zuerst der Server-Stand: wurde anderswo weitergehört, geht es dort weiter. */
  async abspielen(): Promise<void> {
    const b = this.buch;
    if (!b || this.prueft) return;
    const seit = this.pausiertSeit;
    if (seit !== null && this.uhr() - seit > PAUSE_PRUEFEN_AB_MS) {
      this.prueft = true;
      let server = null;
      try {
        server = await Promise.race([
          api.fortschritt(b.id),
          new Promise<null>((r) => setTimeout(() => r(null), STAND_PRUEFEN_MS)),
        ]);
      } catch {
        // nicht erreichbar: an der eigenen Stelle weiter
      } finally {
        this.prueft = false;
      }
      if (this.buch !== b) return;
      const ziel = fremdeSekunden(server, b.fortschritt.zuletztGespeichertSek, this.sekunden);
      if (ziel !== null) {
        b.fortschritt.standUebernommen(ziel);
        this.positionieren(b, ziel, false);
      }
      this.pausiertSeit = null;
    }
    // C17: Ein fertig gehörtes Buch bleibt am Ende stehen wie in der App (ExoPlayer ENDED): kein
    // Neustart, kein Save, der «fertig» überschriebe. Von vorn nur über «Von vorn» oder einen Sprung.
    if (this.amEnde) return;
    this.abspielenRoh();
  }

  pause(): void {
    this.m?.pause();
  }

  vor30(): void {
    this.suchen(this.sekunden + SPRUNG_S);
  }

  zurueck30(): void {
    this.suchen(this.sekunden - SPRUNG_S);
  }

  /** Springt an den Anfang von Kapitel `i`. */
  kapitel(i: number): void {
    const k = this.inhalt?.kapitel[i];
    if (k) this.suchen(k.start);
  }

  naechstesKapitel(): void {
    if (!this.inhalt?.kapitel.length) return this.vor30();
    if (this.kapitelIndex + 1 < this.inhalt.kapitel.length) this.kapitel(this.kapitelIndex + 1);
  }

  vorigesKapitel(): void {
    const k = this.kapitelJetzt;
    if (!k) return this.zurueck30();
    this.kapitel(this.sekunden - k.start > KAPITEL_ANFANG_S ? this.kapitelIndex : Math.max(0, this.kapitelIndex - 1));
  }

  /** Springt auf `gesamt` (Buchzeit) und speichert sofort. */
  suchen(gesamt: number): void {
    const b = this.buch;
    if (!b) return;
    const von = this.sekunden;
    const nach = Math.min(Math.max(gesamt, 0), b.dauer);
    this.positionieren(b, nach, !this.medium().paused);
    b.fortschritt.sprung(von, nach);
  }

  tempo(t: number): void {
    this.tempoWert = t;
    if (this.m) this.tempoSetzen(this.m);
    this.positionMelden();
  }

  /** Schlaftimer: Minuten, «Kapitelende» oder aus (null). */
  schlaftimer(wahl: number | 'kapitel' | null): void {
    if (wahl === null) this.schlaf.aus();
    else if (wahl === 'kapitel') {
      const k = this.kapitelJetzt;
      if (!k) return;
      this.schlaf.kapitelende(k.ende);
      this.schlaf.positionGeaendert(this.sekunden, k.ende);
    } else this.schlaf.minuten(wahl);
  }

  /** Spieler schliessen: Stelle sichern, anhalten, nichts mehr geladen. */
  async beenden(): Promise<void> {
    const b = this.buch;
    this.loesen();
    if (b) await b.fortschritt.beenden(true);
  }

  /**
   * Verwirft die Wiedergabe ohne zu speichern («Von vorn», Löschen, Abmelden); mit `buchId` nur, wenn
   * genau dieses Buch geladen ist. Wartet auf schon laufende Speicherungen.
   */
  async verwerfen(buchId?: string): Promise<void> {
    if (buchId !== undefined && this.buchId !== buchId) return;
    const b = this.buch;
    this.auftrag++; // ein laufendes Laden verfällt
    this.loesen(false);
    if (b) await b.fortschritt.abwarten();
  }

  /** Für Tests: bis alle angestossenen Speicherungen durch sind. */
  async warten(): Promise<void> {
    await this.buch?.fortschritt.abwarten();
  }

  // --- intern ---

  private ladefehler(text: string) {
    this.laedt = false;
    this.fehler = text;
    meldung(text);
  }

  /** Nichts mehr geladen; mit `sichern` geht die Stelle vorher noch an den Speicherer. */
  private loesen(sichern = true) {
    const b = this.buch;
    if (b && sichern) this.positionMelden();
    this.buch = null;
    const m = this.m;
    if (m) {
      m.pause();
      m.removeAttribute('src');
      m.load();
      m.volume = 1;
    }
    this.schlaf.aus();
    if (b || this.buchId) mediaSession.leeren();
    this.buchId = null;
    this.titel = '';
    this.autor = null;
    this.inhalt = null;
    this.laedt = false;
    this.laeuft = false;
    this.sekunden = 0;
    this.fehler = null;
    this.amEnde = false;
    this.pausiertSeit = null;
  }

  private medium(): Medium {
    if (this.m) return this.m;
    const m = this.neuesMedium();
    this.m = m;
    m.addEventListener('loadedmetadata', () => {
      const b = this.buch;
      if (!b) return;
      if (b.zielOffset !== null) m.currentTime = b.zielOffset;
      b.zielOffset = null;
      this.tempoSetzen(m);
      this.positionMelden();
    });
    m.addEventListener('timeupdate', () => {
      const b = this.buch;
      if (!b || b.zielOffset !== null) return;
      this.sekunden = gesamtVon(b.inhalt.spuren, b.spur, m.currentTime);
      b.fortschritt.position(this.sekunden, b.dauer, !m.paused);
      const k = this.kapitelJetzt;
      if (k) this.schlaf.positionGeaendert(this.sekunden, k.ende);
    });
    m.addEventListener('play', () => {
      if (!this.buch) return;
      this.laeuft = true;
      this.pausiertSeit = null;
      mediaSession.zustand(true);
      this.positionMelden();
    });
    m.addEventListener('pause', () => {
      const b = this.buch;
      if (!b) return;
      // Am Ende jeder Spur hält der Browser an: beim Spurwechsel ist das keine Pause, am Buchende
      // speichert `ended` (mit fertig), hier nichts.
      if (m.ended) return;
      this.laeuft = false;
      this.pausiertSeit = this.uhr();
      mediaSession.zustand(false);
      this.positionMelden();
      b.fortschritt.position(this.sekunden, b.dauer, false);
      b.fortschritt.pause();
    });
    m.addEventListener('ended', () => {
      const b = this.buch;
      if (!b) return;
      if (b.spur < b.inhalt.spuren.length - 1) {
        this.ladeSpur(b, b.spur + 1, 0, true);
        return;
      }
      // Ende der letzten Spur: nur hier gilt das Buch als fertig gehört.
      this.amEnde = true;
      this.laeuft = false;
      this.pausiertSeit = this.uhr();
      mediaSession.zustand(false);
      this.sekunden = b.dauer;
      b.fortschritt.ende(b.dauer);
    });
    m.addEventListener('ratechange', () => this.positionMelden());
    m.addEventListener('error', () => {
      if (!this.buch || !m.error) return;
      this.laeuft = false;
      this.fehler = 'Wiedergabe fehlgeschlagen';
      meldung(this.fehler);
      // Abgelaufene Sitzung? Eine 401 hier meldet ab (das Audio-Element sieht den Status nicht).
      void api.ich().catch(() => {});
    });
    window.addEventListener('pagehide', () => {
      const b = this.buch;
      if (!b) return;
      b.fortschritt.position(this.sekunden, b.dauer, false);
      void b.fortschritt.beenden(true);
    });
    return m;
  }

  /** Spur `index` laden, nach den Metadaten auf `offset` setzen; `spielen` startet die Wiedergabe. */
  private ladeSpur(b: Geladen, index: number, offset: number, spielen: boolean) {
    const m = this.medium();
    b.spur = index;
    b.zielOffset = offset > 0 ? offset : null;
    m.src = api.spurUrl(b.id, index);
    // Eine neue Quelle setzt playbackRate auf defaultPlaybackRate zurück: beides setzen.
    this.tempoSetzen(m);
    if (spielen) this.abspielenRoh();
  }

  /** Auf `gesamt` stellen, über Spurgrenzen hinweg; `spielen` gilt nur bei einem Spurwechsel. */
  private positionieren(b: Geladen, gesamt: number, spielen: boolean) {
    const m = this.medium();
    const { index, offset } = spurBei(b.inhalt.spuren, gesamt);
    this.amEnde = false;
    this.sekunden = gesamt;
    b.fortschritt.position(gesamt, b.dauer, false);
    if (index !== b.spur) this.ladeSpur(b, index, offset, spielen);
    else if (b.zielOffset !== null) b.zielOffset = offset > 0 ? offset : null;
    else m.currentTime = offset;
    this.positionMelden();
  }

  private abspielenRoh() {
    this.medium()
      .play()
      .catch((e: unknown) => {
        // Ohne Klick (direkt geöffnete Adresse) sperrt der Browser die Wiedergabe: ▶ zeigen.
        if (e instanceof DOMException && e.name === 'NotAllowedError') this.laeuft = false;
      });
  }

  private tempoSetzen(m: Medium) {
    m.defaultPlaybackRate = this.tempoWert;
    m.playbackRate = this.tempoWert;
    m.preservesPitch = true;
  }

  private positionMelden() {
    if (this.buch) mediaSession.position(this.buch.dauer, this.sekunden, this.tempoWert);
  }

  private kanalOeffnen() {
    if (this.kanal || typeof BroadcastChannel === 'undefined') return;
    const k = new BroadcastChannel(KANAL);
    k.onmessage = (e: MessageEvent<Nachricht>) => {
      if (e.data?.art === 'verwerfen' && typeof e.data.buchId === 'string') void this.verwerfen(e.data.buchId);
    };
    // Node (Tests) hielte den Prozess sonst offen.
    (k as { unref?: () => void }).unref?.();
    this.kanal = k;
  }
}

/** Der eine Spieler der Seite. */
export const spieler = new Spieler();

/**
 * Stoppt die Wiedergabe von `buchId` ohne zu speichern, hier und in allen anderen Tabs (C11):
 * vor «Von vorn beginnen» und vor dem Löschen, sonst schriebe der laufende Spieler die alte Stelle zurück.
 */
export async function wiedergabeVerwerfen(buchId: string): Promise<void> {
  if (typeof BroadcastChannel !== 'undefined') {
    const k = new BroadcastChannel(KANAL);
    k.postMessage({ art: 'verwerfen', buchId } satisfies Nachricht);
    k.close();
  }
  await spieler.verwerfen(buchId);
}
