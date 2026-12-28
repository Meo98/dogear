import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Speicherer, PAUSE_PRUEFEN_AB_MS } from './speicherer';
import { comicSetzen, epubSetzen } from './fortschritt';
import { anmelden, sitzung } from '../lib/sitzung.svelte';
import { route } from '../lib/router';
import type { Fortschritt, FortschrittSetzen } from '../lib/api/modelle';

type Aufruf = { url: string; init: RequestInit };

let aufrufe: Aufruf[];
let antworten: (() => Response)[];
let uhr: number;
let speicherer: Speicherer[];

const leer = () => new Response(null, { status: 204 });
function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** Nur die PUTs auf den Fortschritt. */
const puts = () => aufrufe.filter((a) => a.init.method === 'PUT');

function neu(buchId = 'b1', start?: Fortschritt | FortschrittSetzen) {
  const s = new Speicherer(buchId, { jetzt: () => uhr, start });
  speicherer.push(s);
  return s;
}

function sichtbarkeit(zustand: 'visible' | 'hidden') {
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => zustand });
  document.dispatchEvent(new Event('visibilitychange'));
}

/** Tab länger als PAUSE_PRUEFEN_AB_MS verborgen, dann wieder sichtbar. */
async function langePause() {
  sichtbarkeit('hidden');
  await warte(PAUSE_PRUEFEN_AB_MS + 1000);
  sichtbarkeit('visible');
}

/** Zeit vorrücken (Fake-Timer und die eigene Uhr) und offene Promises abarbeiten. */
async function warte(ms: number) {
  uhr += ms;
  await vi.advanceTimersByTimeAsync(ms);
}

beforeEach(() => {
  vi.useFakeTimers();
  aufrufe = [];
  antworten = [];
  speicherer = [];
  uhr = 1_000_000;
  sessionStorage.clear();
  history.replaceState(null, '', '/lesen/b1');
  sitzung.benutzer = 'leser';
  Speicherer.konto = 'leser';
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit = {}) => {
      aufrufe.push({ url, init });
      return (antworten.shift() ?? leer)();
    }),
  );
});

afterEach(() => {
  vi.restoreAllMocks();
  for (const s of speicherer) s.beenden();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  sichtbarkeit('visible');
});

describe('Speicherer', () => {
  it('speichertNach2sRuhe', async () => {
    const s = neu();
    s.melden(comicSetzen(1, 10));
    await warte(1500);
    s.melden(comicSetzen(2, 10));
    await warte(1500);
    expect(puts()).toHaveLength(0);
    await warte(600);
    expect(puts()).toHaveLength(1);
    expect(puts()[0].url).toBe('/api/buch/b1/fortschritt');
    expect(JSON.parse(puts()[0].init.body as string)).toEqual(comicSetzen(2, 10));
  });

  it('unveraenderteStelleWirdNichtGespeichert', async () => {
    const s = neu();
    s.melden(epubSetzen('{"href":"a"}', 0.3));
    await warte(2000);
    expect(puts()).toHaveLength(1);
    s.melden(epubSetzen('{"href":"a"}', 0.3));
    await warte(2000);
    await s.sofort();
    expect(puts()).toHaveLength(1);
    s.melden(epubSetzen('{"href":"b"}', 0.3));
    await warte(2000);
    expect(puts()).toHaveLength(2);
  });

  it('pagehideMitKeepalive', async () => {
    const s = neu();
    s.melden(comicSetzen(3, 10));
    window.dispatchEvent(new Event('pagehide'));
    await vi.advanceTimersByTimeAsync(0);
    expect(puts()).toHaveLength(1);
    expect(puts()[0].init.keepalive).toBe(true);

    s.melden(comicSetzen(4, 10));
    sichtbarkeit('hidden');
    await vi.advanceTimersByTimeAsync(0);
    expect(puts()).toHaveLength(2);
    expect(puts()[1].init.keepalive).toBe(true);
    // Der Ruhe-Timer ist erledigt: kein zweiter Aufruf für denselben Stand.
    await warte(3000);
    expect(puts()).toHaveLength(2);
  });

  it('fehlschlagBleibtOffenInSessionStorage', async () => {
    const s = neu();
    antworten.push(() => json(500, { meldung: 'kaputt' }));
    s.melden(comicSetzen(3, 10));
    await warte(2000);
    expect(puts()).toHaveLength(1);
    const offen = JSON.parse(sessionStorage.getItem('liber.offen.b1')!);
    expect(offen.stand).toEqual(comicSetzen(3, 10));

    // Nächster Anlass versucht es nochmals, Erfolg räumt auf.
    await s.sofort();
    expect(puts()).toHaveLength(2);
    expect(JSON.parse(puts()[1].init.body as string)).toEqual(comicSetzen(3, 10));
    expect(sessionStorage.getItem('liber.offen.b1')).toBeNull();
  });

  it('nach401AnmeldungUndOffenerStandWirdNachgereicht', async () => {
    const s = neu();
    antworten.push(() => json(401, { meldung: 'abgelaufen' }));
    s.melden(comicSetzen(6, 10));
    await warte(2000);
    // 401 beendet die Sitzung und führt zur Anmeldung, mit dem Weg zurück.
    expect(sitzung.benutzer).toBeNull();
    expect(route.ziel).toEqual({ seite: 'anmelden' });
    expect(route.zustand).toEqual({ zurueck: '/lesen/b1' });
    expect(sessionStorage.getItem('liber.offen.b1')).not.toBeNull();
    s.beenden();

    antworten.push(() => json(200, { benutzer: 'leser' }));
    await anmelden('leser', 'geheim');
    await vi.advanceTimersByTimeAsync(0);
    expect(route.ziel).toEqual({ seite: 'lesen', id: 'b1' });
    const nachgereicht = puts().at(-1)!;
    expect(puts()).toHaveLength(2);
    expect(nachgereicht.url).toBe('/api/buch/b1/fortschritt');
    expect(JSON.parse(nachgereicht.init.body as string)).toEqual(comicSetzen(6, 10));
    expect(sessionStorage.getItem('liber.offen.b1')).toBeNull();
  });

  describe('nachreichen prüft zuerst den Server-Stand', () => {
    const serverStand = (locator: string, anteil: number): Fortschritt => ({
      buchId: 'b1', anteil, locator, fertig: false, aktualisiert: 5, sekunden: 0,
    });

    /** Öffnet b1 am Server-Stand `start`, speichert erfolgreich `gut` und lässt `offen` scheitern. */
    async function offenLassen(start: Fortschritt, gut: FortschrittSetzen | null, offen: FortschrittSetzen) {
      const s = neu('b1', start);
      if (gut) {
        s.melden(gut);
        await s.sofort();
      }
      antworten.push(() => json(500, { meldung: 'kaputt' }));
      s.melden(offen);
      await s.sofort();
      expect(sessionStorage.getItem('liber.offen.b1')).not.toBeNull();
      return puts().length;
    }

    it('unveraendertGehtMitPut', async () => {
      const start = serverStand(comicSetzen(1, 10).locator!, 0.2);
      const vorher = await offenLassen(start, comicSetzen(2, 10), comicSetzen(3, 10));
      // Server steht noch dort, wo dieser Tab zuletzt erfolgreich gespeichert hat.
      antworten.push(() => json(200, serverStand(comicSetzen(2, 10).locator!, 0.3)));
      await Speicherer.nachreichen();
      expect(aufrufe.at(-2)!.init.method ?? 'GET').toBe('GET');
      expect(puts()).toHaveLength(vorher + 1);
      expect(JSON.parse(puts().at(-1)!.init.body as string)).toEqual(comicSetzen(3, 10));
      expect(sessionStorage.getItem('liber.offen.b1')).toBeNull();
    });

    it('ohneServerStandGehtMitPut', async () => {
      const s = neu('b1');
      antworten.push(() => json(500, { meldung: 'kaputt' }));
      s.melden(comicSetzen(3, 10));
      await s.sofort();
      antworten.push(leer); // weiterhin kein Stand (204)
      await Speicherer.nachreichen();
      expect(puts()).toHaveLength(2);
      expect(sessionStorage.getItem('liber.offen.b1')).toBeNull();
    });

    it('anderesGeraetHatWeitergelesenKeinPut', async () => {
      const start = serverStand(comicSetzen(1, 10).locator!, 0.2);
      const vorher = await offenLassen(start, null, comicSetzen(3, 10));
      // Die App hat inzwischen bis Seite 8 gelesen: der alte Web-Stand darf das nicht überschreiben.
      antworten.push(() => json(200, serverStand(comicSetzen(8, 10).locator!, 0.9)));
      await Speicherer.nachreichen();
      expect(puts()).toHaveLength(vorher);
      expect(sessionStorage.getItem('liber.offen.b1')).toBeNull();
    });

    it('ladenScheitertEintragBleibt', async () => {
      const start = serverStand(comicSetzen(1, 10).locator!, 0.2);
      const vorher = await offenLassen(start, null, comicSetzen(3, 10));
      antworten.push(() => json(500, { meldung: 'kaputt' }));
      await Speicherer.nachreichen();
      expect(puts()).toHaveLength(vorher);
      expect(JSON.parse(sessionStorage.getItem('liber.offen.b1')!).stand).toEqual(comicSetzen(3, 10));
    });
  });

  it('offenerStandEinesAnderenKontosGehtNichtMit', async () => {
    sessionStorage.setItem('liber.offen.b2', JSON.stringify({ konto: 'jemand', stand: comicSetzen(1, 10) }));
    await Speicherer.nachreichen();
    expect(puts()).toHaveLength(0);
  });

  it('nachLangerPauseFremdenStandAnbieten', async () => {
    const s = neu();
    s.melden(epubSetzen('{"href":"a"}', 0.3));
    await warte(2000);
    await langePause();
    const fremd: Fortschritt = {
      buchId: 'b1',
      anteil: 0.6,
      locator: '{"href":"z"}',
      fertig: false,
      aktualisiert: uhr - 10_000,
      sekunden: null,
    };
    antworten.push(() => json(200, fremd));
    expect(await s.pruefeFremd(0.3)).toEqual(fremd);
    expect(aufrufe.at(-1)!.init.method).toBe('GET');

    // Derselbe Server-Stand ist jetzt bekannt: kein zweites Angebot.
    await langePause();
    antworten.push(() => json(200, fremd));
    expect(await s.pruefeFremd(0.3)).toBeNull();

    // Server steht dort, wo dieser Tab zuletzt gespeichert hat: kein Angebot.
    await langePause();
    antworten.push(() => json(200, { ...fremd, locator: '{"href":"a"}', anteil: 0.3 }));
    expect(await s.pruefeFremd(0.3)).toBeNull();
  });

  it('uhrabweichungZaehltNicht', async () => {
    // Browser-Uhr eine Stunde vor bzw. nach dem Server: entschieden wird nur nach Inhalt.
    for (const versatz of [3_600_000, -3_600_000]) {
      const s = neu('b1', { anteil: 0.3, locator: '{"href":"a"}' });
      // Eigener Stand, Server-Zeit scheinbar «jünger»: kein falsches Angebot.
      await langePause();
      antworten.push(() =>
        json(200, { buchId: 'b1', anteil: 0.3, locator: '{"href":"a"}', fertig: false, aktualisiert: uhr - versatz, sekunden: null }),
      );
      expect(await s.pruefeFremd(0.3)).toBeNull();
      // Fremder Stand, Server-Zeit scheinbar «älter»: Angebot fehlt nicht.
      await langePause();
      const fremd = { buchId: 'b1', anteil: 0.7, locator: '{"href":"z"}', fertig: false, aktualisiert: uhr - versatz, sekunden: null };
      antworten.push(() => json(200, fremd));
      expect(await s.pruefeFremd(0.3)).toEqual(fremd);
      s.beenden();
    }
  });

  it('hoerbuchFremdErstAb5sUndNichtFertig', async () => {
    const s = neu('h1', { buchId: 'h1', anteil: 0.1, locator: null, fertig: false, aktualisiert: 5, sekunden: 100 });
    const stand = (sekunden: number, fertig = false): Fortschritt => ({
      buchId: 'h1', anteil: sekunden / 1000, locator: null, fertig, aktualisiert: 1, sekunden,
    });
    await langePause();
    antworten.push(() => json(200, stand(104)));
    expect(await s.pruefeFremd(0.1)).toBeNull();
    await langePause();
    antworten.push(() => json(200, stand(900, true)));
    expect(await s.pruefeFremd(0.1)).toBeNull();
    await langePause();
    antworten.push(() => json(200, stand(300)));
    expect((await s.pruefeFremd(0.1))?.sekunden).toBe(300);
  });

  it('startStandWirdNichtNochmalsGespeichert', async () => {
    // Leser meldet nach dem ersten Sprung die Startstelle: kein PUT.
    const s = neu('c1', { buchId: 'c1', anteil: 0.1, locator: comicSetzen(0, 10).locator, fertig: false, aktualisiert: 5, sekunden: null });
    s.melden(comicSetzen(0, 10));
    await warte(2000);
    await s.sofort();
    expect(puts()).toHaveLength(0);
    // Ohne Server-Stand: Anfang (Seite 0 eines EPUB, Anteil 0) wie «noch nichts».
    const e = neu('e1', { anteil: 0, locator: '{"href":"start"}' });
    e.melden(epubSetzen('{"href":"start"}', 0));
    await warte(2000);
    expect(puts()).toHaveLength(0);
    s.melden(comicSetzen(1, 10));
    await warte(2000);
    expect(puts()).toHaveLength(1);
  });

  it('volleSessionStorageBlockiertNicht', async () => {
    const s = neu();
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('voll', 'QuotaExceededError');
    });
    antworten.push(() => json(500, { meldung: 'kaputt' }));
    s.melden(comicSetzen(3, 10));
    await warte(2000);
    // Kette bleibt nicht hängen oder abgelehnt: der nächste Anlass speichert.
    await expect(s.sofort()).resolves.toBeUndefined();
    expect(puts()).toHaveLength(2);
    s.melden(comicSetzen(4, 10));
    await expect(s.sofort()).resolves.toBeUndefined();
    expect(puts()).toHaveLength(3);
  });

  it('kurzePauseFragtNicht', async () => {
    const s = neu();
    s.melden(epubSetzen('{"href":"a"}', 0.3));
    await warte(2000);
    const vorher = aufrufe.length;
    sichtbarkeit('hidden');
    await warte(PAUSE_PRUEFEN_AB_MS - 1000);
    sichtbarkeit('visible');
    expect(await s.pruefeFremd(0.3)).toBeNull();
    // Ausser dem Speichern beim Verbergen kein Aufruf, vor allem kein GET.
    expect(aufrufe.slice(vorher).filter((a) => (a.init.method ?? 'GET') === 'GET')).toHaveLength(0);
  });
});
