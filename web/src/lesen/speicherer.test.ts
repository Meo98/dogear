import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Speicherer, PAUSE_PRUEFEN_AB_MS } from './speicherer';
import { comicSetzen, epubSetzen } from './fortschritt';
import { anmelden, sitzung } from '../lib/sitzung.svelte';
import { route } from '../lib/router';
import type { Fortschritt } from '../lib/api/modelle';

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

function neu(buchId = 'b1') {
  const s = new Speicherer(buchId, { jetzt: () => uhr });
  speicherer.push(s);
  return s;
}

function sichtbarkeit(zustand: 'visible' | 'hidden') {
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => zustand });
  document.dispatchEvent(new Event('visibilitychange'));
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

  it('offenerStandEinesAnderenKontosGehtNichtMit', async () => {
    sessionStorage.setItem('liber.offen.b2', JSON.stringify({ konto: 'jemand', stand: comicSetzen(1, 10) }));
    await Speicherer.nachreichen();
    expect(puts()).toHaveLength(0);
  });

  it('nachLangerPauseFremdenStandAnbieten', async () => {
    const s = neu();
    s.melden(epubSetzen('{"href":"a"}', 0.3));
    await warte(2000);
    sichtbarkeit('hidden');
    await warte(PAUSE_PRUEFEN_AB_MS + 1000);
    sichtbarkeit('visible');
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

    // Server-Stand älter als der eigene letzte Save: kein Angebot.
    sichtbarkeit('hidden');
    await warte(PAUSE_PRUEFEN_AB_MS + 1000);
    sichtbarkeit('visible');
    antworten.push(() => json(200, { ...fremd, aktualisiert: 1 }));
    expect(await s.pruefeFremd(0.3)).toBeNull();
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
