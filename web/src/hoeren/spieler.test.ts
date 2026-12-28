import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Spieler, type Medium } from './spieler.svelte';
import type { BuchDetail, Fortschritt, HoerbuchInhalt } from '../lib/api/modelle';

/** HTMLMediaElement-Attrappe: nur das, was der Spieler braucht; `src` setzen wirkt wie der Ladealgorithmus. */
class Attrappe extends EventTarget implements Medium {
  #src = '';
  currentTime = 0;
  duration = NaN;
  paused = true;
  ended = false;
  playbackRate = 1;
  defaultPlaybackRate = 1;
  preservesPitch = false;
  volume = 1;
  error: MediaError | null = null;
  play = vi.fn(async () => {
    this.ended = false;
    if (this.paused) {
      this.paused = false;
      this.dispatchEvent(new Event('play'));
    }
  });
  pause = vi.fn(() => {
    if (!this.paused) {
      this.paused = true;
      this.dispatchEvent(new Event('pause'));
    }
  });
  load = vi.fn();
  get src() {
    return this.#src;
  }
  set src(wert: string) {
    // Wie im Browser: neue Quelle setzt das Tempo auf defaultPlaybackRate und die Zeit auf 0.
    this.#src = wert;
    this.currentTime = 0;
    this.ended = false;
    this.playbackRate = this.defaultPlaybackRate;
  }
  removeAttribute(name: string) {
    if (name === 'src') this.#src = '';
  }
  /** Metadaten der Spur geladen. */
  geladen(dauer: number) {
    this.duration = dauer;
    this.dispatchEvent(new Event('loadedmetadata'));
  }
  /** Spur bis zum Schluss gelaufen (Reihenfolge wie im Browser: pause, dann ended). */
  zuEnde() {
    this.currentTime = this.duration;
    this.ended = true;
    this.paused = true;
    this.dispatchEvent(new Event('timeupdate'));
    this.dispatchEvent(new Event('pause'));
    this.dispatchEvent(new Event('ended'));
  }
}

const inhalt: HoerbuchInhalt = {
  buchId: 'b1',
  dauer: 300,
  kapitel: [
    { index: 0, titel: 'Eins', start: 0, ende: 50 },
    { index: 1, titel: 'Zwei', start: 50, ende: 180 },
    { index: 2, titel: 'Drei', start: 180, ende: 300 },
  ],
  spuren: [
    { index: 0, start: 0, dauer: 100, mime: 'audio/mpeg' },
    { index: 1, start: 100, dauer: 100, mime: 'audio/mpeg' },
    { index: 2, start: 200, dauer: 100, mime: 'audio/mpeg' },
  ],
};

const detail: BuchDetail = {
  kurz: {
    id: 'b1',
    titel: 'Der Process',
    autor: 'Franz Kafka',
    reihe: null,
    format: 'HOERBUCH',
    hinzugefuegt: 1,
    fortschritt: 0.1,
    dauerSekunden: 300,
  },
  beschreibung: null,
  seiten: null,
  dauerSekunden: 300,
  dateiGroesse: null,
  ausAnfrage: false,
};

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

let stand: () => Response;
let gesetzt: { pfad: string; body: unknown }[];
let medium: Attrappe;
let jetzt: number;

function neuerSpieler() {
  return new Spieler({ medium: () => (medium = new Attrappe()), uhr: () => jetzt });
}

beforeEach(() => {
  jetzt = 1_000_000;
  medium = undefined as unknown as Attrappe;
  gesetzt = [];
  stand = () => json(200, { buchId: 'b1', anteil: 0.5, locator: null, fertig: false, aktualisiert: 1, sekunden: 150 } satisfies Fortschritt);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      if (methode === 'PUT') {
        gesetzt.push({ pfad, body: JSON.parse(init.body as string) });
        return new Response(null, { status: 204 });
      }
      if (pfad === '/api/buch/b1/hoerbuch') return json(200, inhalt);
      if (pfad === '/api/buch/b1') return json(200, detail);
      if (pfad === '/api/buch/b1/fortschritt') return stand();
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
  Reflect.deleteProperty(navigator, 'mediaSession');
});

describe('spieler', () => {
  it('naechsteSpurAmEnde', async () => {
    const s = neuerSpieler();
    await s.starten('b1');
    // Start bei 150 s: Spur 1, 50 s hinein.
    expect(medium.src).toBe('/api/buch/b1/spur/1');
    expect(medium.play).toHaveBeenCalledTimes(1);
    medium.geladen(100);
    expect(medium.currentTime).toBe(50);
    expect(s.sekunden).toBe(150);
    expect(s.titel).toBe('Der Process');
    expect(s.kapitelIndex).toBe(1);

    jetzt += 10_000;
    medium.zuEnde();
    // Spurwechsel ist keine Pause und kein Ende des Buchs.
    expect(s.laeuft).toBe(true);
    expect(medium.src).toBe('/api/buch/b1/spur/2');
    expect(medium.play).toHaveBeenCalledTimes(2);
    medium.geladen(100);
    expect(medium.currentTime).toBe(0);
    expect(s.sekunden).toBe(200);
    await s.warten();
    expect(gesetzt.every((g) => (g.body as { fertig?: unknown }).fertig !== true)).toBe(true);

    // Ende der letzten Spur: einziger Weg zu fertig.
    medium.zuEnde();
    await s.warten();
    expect(s.laeuft).toBe(false);
    expect(gesetzt.at(-1)).toEqual({
      pfad: '/api/buch/b1/fortschritt',
      body: { anteil: 1, locator: null, fertig: true, sekunden: 300, dauer: 300 },
    });
    // Das Anhalten am Buchende speichert nicht zusätzlich ohne fertig.
    expect(gesetzt.filter((g) => (g.body as { sekunden: number }).sekunden === 300)).toHaveLength(1);
  });

  it('nichtLesbarSpieltNicht', async () => {
    stand = () => json(500, { meldung: 'kaputt' });
    const s = neuerSpieler();
    await s.starten('b1');
    expect(s.fehler).toBe('Fortschritt konnte nicht geladen werden');
    // Kein Audio geladen und nichts abgespielt, also auch nichts gespeichert.
    expect(medium).toBeUndefined();
    s.vor30();
    await s.warten();
    expect(gesetzt).toEqual([]);

    // Nochmals: jetzt gelingt das Lesen, «noch keiner» (204) beginnt bei 0.
    stand = () => new Response(null, { status: 204 });
    await s.starten('b1');
    expect(s.fehler).toBeNull();
    expect(medium.src).toBe('/api/buch/b1/spur/0');
    expect(medium.play).toHaveBeenCalled();
  });

  it('mediaSessionHandlerGesetzt', async () => {
    const handler = new Map<string, MediaSessionActionHandler | null>();
    const sitzung = {
      metadata: null as MediaMetadata | null,
      playbackState: 'none',
      setActionHandler: vi.fn((a: string, h: MediaSessionActionHandler | null) => handler.set(a, h)),
      setPositionState: vi.fn(),
    };
    Object.defineProperty(navigator, 'mediaSession', { value: sitzung, configurable: true });
    vi.stubGlobal(
      'MediaMetadata',
      class {
        constructor(public init: MediaMetadataInit) {}
      },
    );
    const s = neuerSpieler();
    await s.starten('b1');
    medium.geladen(100);

    for (const a of ['play', 'pause', 'seekbackward', 'seekforward', 'seekto', 'previoustrack', 'nexttrack']) {
      expect(handler.get(a), a).toBeTypeOf('function');
    }
    const meta = (sitzung.metadata as unknown as { init: MediaMetadataInit }).init;
    expect(meta.title).toBe('Der Process');
    expect(meta.artist).toBe('Franz Kafka');
    expect(meta.artwork).toEqual([{ src: '/api/buch/b1/cover' }]);
    expect(sitzung.playbackState).toBe('playing');
    // Gesamtzeit, nicht Spurzeit.
    expect(sitzung.setPositionState).toHaveBeenLastCalledWith({ duration: 300, position: 150, playbackRate: 1 });

    const rufe = (a: string, d: Partial<MediaSessionActionDetails> = {}) =>
      handler.get(a)!({ action: a as MediaSessionAction, ...d });
    rufe('seekforward');
    expect(s.sekunden).toBe(180);
    expect(medium.currentTime).toBe(80);
    rufe('seekbackward');
    expect(s.sekunden).toBe(150);
    rufe('seekto', { seekTime: 250 });
    expect(s.sekunden).toBe(250);
    expect(medium.src).toBe('/api/buch/b1/spur/2');
    // Kapitel: «Drei» beginnt bei 180 s; mehr als 3 s hinein geht «zurück» an den Kapitelanfang.
    rufe('previoustrack');
    expect(s.sekunden).toBe(180);
    rufe('previoustrack');
    expect(s.sekunden).toBe(50);
    rufe('nexttrack');
    expect(s.sekunden).toBe(180);
    rufe('pause');
    expect(medium.paused).toBe(true);
    expect(sitzung.playbackState).toBe('paused');
    rufe('play');
    expect(medium.paused).toBe(false);
  });

  it('tempoBleibtUeberSpurwechsel', async () => {
    const s = neuerSpieler();
    await s.starten('b1');
    medium.geladen(100);
    s.tempo(1.5);
    expect(medium.playbackRate).toBe(1.5);
    expect(medium.preservesPitch).toBe(true);
    medium.zuEnde();
    expect(medium.src).toBe('/api/buch/b1/spur/2');
    medium.geladen(100);
    expect(medium.playbackRate).toBe(1.5);
    expect(medium.preservesPitch).toBe(true);
    // Auch ein Sprung in eine andere Spur behält das Tempo.
    s.suchen(10);
    expect(medium.src).toBe('/api/buch/b1/spur/0');
    expect(medium.playbackRate).toBe(1.5);
    expect(s.tempoWert).toBe(1.5);
  });

  it('vonVornInAnderemTabStopptOhneSpeichern', async () => {
    const s = neuerSpieler();
    await s.starten('b1');
    medium.geladen(100);
    jetzt += 10_000;
    // Ein anderer Tab setzt das Buch zurück (C11).
    const anderer = new BroadcastChannel('liber.wiedergabe');
    anderer.postMessage({ art: 'verwerfen', buchId: 'b1' });
    anderer.close();
    await vi.waitFor(() => expect(s.buchId).toBeNull());
    expect(medium.paused).toBe(true);
    expect(medium.src).toBe('');
    await new Promise((r) => setTimeout(r, 0));
    expect(gesetzt).toEqual([]);
    s.vor30();
    expect(medium.play).toHaveBeenCalledTimes(1);
  });

  it('playNachEndeBleibtAmEnde', async () => {
    const s = neuerSpieler();
    await s.starten('b1');
    medium.geladen(100);
    jetzt += 10_000;
    medium.zuEnde(); // Spur 1 → 2
    medium.geladen(100);
    medium.zuEnde(); // Buchende
    await s.warten();
    const vorher = gesetzt.length;
    const plays = medium.play.mock.calls.length;
    // C17: ▶ auf einem fertig gehörten Buch springt nicht auf 0 und speichert nichts (wie die App).
    jetzt += 1_000;
    await s.abspielen();
    await s.warten();
    expect(medium.src).toBe('/api/buch/b1/spur/2');
    expect(medium.currentTime).toBe(100);
    expect(s.sekunden).toBe(300);
    expect(medium.play.mock.calls.length).toBe(plays);
    expect(gesetzt.slice(vorher).filter((g) => (g.body as { sekunden: number }).sekunden === 0)).toEqual([]);
    expect(gesetzt.length).toBe(vorher);
    // Ein ausdrücklicher Sprung macht es wieder abspielbar.
    s.suchen(10);
    await s.abspielen();
    expect(medium.play.mock.calls.length).toBe(plays + 1);
  });
});
