import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { abgleich, abgleichStarten, TREFFER_ABGELAUFEN } from './abgleich.svelte';
import { gehe } from '../lib/router';
import type { BuchKurz, Treffer } from '../lib/api/modelle';

// Nur gegen den fetch-Mock: nie ein echter Abgleich gegen ABS.

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function buch(rest: Partial<BuchKurz> = {}): BuchKurz {
  return {
    id: 'li_1',
    titel: 'Kafka Der Process',
    autor: 'Franz Kafka',
    reihe: null,
    format: 'EPUB',
    hinzugefuegt: 1,
    fortschritt: null,
    dauerSekunden: null,
    ...rest,
  };
}

const treffer: Treffer = {
  trefferId: 't1',
  anbieter: 'google',
  titel: 'Der Process',
  untertitel: null,
  autoren: 'Franz Kafka',
  jahr: '1925',
  reihe: null,
  reihenNummer: null,
  beschreibung: null,
  hatCover: true,
};

type Aufruf = { pfad: string; methode: string; body?: string; signal?: AbortSignal | null };
let aufrufe: Aufruf[];
let antwort: (a: Aufruf) => Response | Promise<Response>;

beforeEach(() => {
  abgleich.schliessen();
  aufrufe = [];
  antwort = () => json(200, [treffer]);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const a = { pfad, methode: init.method ?? 'GET', body: init.body as string | undefined, signal: init.signal };
      aufrufe.push(a);
      return antwort(a);
    }),
  );
});

afterEach(() => {
  abgleich.schliessen();
  vi.unstubAllGlobals();
});

const suchen = () => aufrufe.filter((a) => a.methode === 'GET' && a.pfad.includes('/treffer?'));
const parameter = (a: Aufruf) => new URL(a.pfad, 'http://x').searchParams;

/** Wartet, bis alle angestossenen Antworten verarbeitet sind. */
const fertig = () => new Promise((r) => setTimeout(r, 0));

describe('abgleich', () => {
  it('hoerbuchStartetMitAudible', async () => {
    abgleich.oeffnen(buch({ format: 'HOERBUCH' }), 1700);
    expect(abgleich.anbieter).toBe('audible.de');
    expect(suchen()).toHaveLength(1);
    const p = parameter(suchen()[0]);
    expect(new URL(suchen()[0].pfad, 'http://x').pathname).toBe('/api/verwaltung/buch/li_1/treffer');
    expect(p.get('anbieter')).toBe('audible.de');
    expect(p.get('titel')).toBe('Kafka Der Process');
    expect(p.get('autor')).toBe('Franz Kafka');
    await fertig();
    expect(abgleich.ergebnis).toEqual({ art: 'fertig', treffer: [treffer] });
  });

  it('buchStartetMitOpenLibrary', async () => {
    abgleich.oeffnen(buch({ autor: null }), 1700);
    expect(abgleich.anbieter).toBe('openlibrary');
    expect(abgleich.titel).toBe('Kafka Der Process');
    expect(abgleich.autor).toBe('');
    const p = parameter(suchen()[0]);
    expect(p.get('anbieter')).toBe('openlibrary');
    expect(p.get('autor')).toBe('');
    await fertig();
    // Ein anderer Anbieter sucht sofort neu.
    abgleich.anbieterWaehlen('google');
    expect(suchen()).toHaveLength(2);
    expect(parameter(suchen()[1]).get('anbieter')).toBe('google');
  });

  it('neueSucheBrichtAlteAb', async () => {
    let ersteLoesen: (r: Response) => void = () => {};
    antwort = (a) =>
      a.pfad.includes('anbieter=openlibrary')
        ? new Promise<Response>((r) => (ersteLoesen = r))
        : json(200, [{ ...treffer, trefferId: 't2', anbieter: 'itunes' }]);
    abgleich.oeffnen(buch(), 1700);
    const erste = suchen()[0];
    abgleich.anbieterWaehlen('itunes');
    expect(erste.signal?.aborted).toBe(true);
    expect(suchen()[1].signal?.aborted).toBe(false);
    await fertig();
    // Die alte Antwort kommt zu spät und überschreibt die neue nicht.
    ersteLoesen(json(200, [treffer]));
    await fertig();
    expect(abgleich.ergebnis).toEqual({ art: 'fertig', treffer: [{ ...treffer, trefferId: 't2', anbieter: 'itunes' }] });
  });

  it('uebernehmenSchicktStandUndFelder', async () => {
    const onFertig = vi.fn();
    abgleich.oeffnen(buch(), 1700, onFertig);
    await fertig();
    antwort = () => json(200, { buchId: 'li_1', titel: 'Der Process', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1800 });
    await abgleich.uebernehmen('t1', ['TITEL', 'COVER']);
    const post = aufrufe.filter((a) => a.methode === 'POST');
    expect(post).toHaveLength(1);
    expect(post[0].pfad).toBe('/api/verwaltung/buch/li_1/abgleich');
    expect(JSON.parse(post[0].body!)).toEqual({ trefferId: 't1', felder: ['TITEL', 'COVER'], stand: 1700 });
    expect(onFertig).toHaveBeenCalledWith(['TITEL', 'COVER']);
    expect(abgleich.buch).toBeNull();
  });

  it('abgelaufenSuchtNeu', async () => {
    abgleich.oeffnen(buch(), 1700);
    await fertig();
    antwort = (a) =>
      a.methode === 'POST' ? json(404, { meldung: TREFFER_ABGELAUFEN }) : json(200, [{ ...treffer, trefferId: 't9' }]);
    await abgleich.uebernehmen('t1', ['TITEL']);
    expect(abgleich.fehler).toBe('Treffer abgelaufen – bitte neu suchen');
    expect(suchen()).toHaveLength(2);
    await fertig();
    expect(abgleich.ergebnis).toEqual({ art: 'fertig', treffer: [{ ...treffer, trefferId: 't9' }] });
    // Die Meldung bleibt stehen, das Blatt ist noch offen.
    expect(abgleich.fehler).toBe(TREFFER_ABGELAUFEN);
    expect(abgleich.buch?.id).toBe('li_1');
  });

  it('konfliktZeigtMeldung', async () => {
    const onFertig = vi.fn();
    abgleich.oeffnen(buch(), 1700, onFertig);
    await fertig();
    antwort = () => json(409, { meldung: 'Inzwischen geändert – bitte neu laden' });
    await abgleich.uebernehmen('t1', ['TITEL']);
    expect(abgleich.fehler).toBe('Inzwischen geändert – bitte neu laden');
    expect(onFertig).not.toHaveBeenCalled();
    expect(suchen()).toHaveLength(1);
    // 409 kann «Cover im Buchordner» heissen: die Rechte werden frisch geholt.
    expect(aufrufe.some((a) => a.pfad === '/api/verwaltung/rechte')).toBe(true);
  });

  it('konfliktNeuLadenHoltFrischenStand', async () => {
    const onFertig = vi.fn();
    abgleich.oeffnen(buch(), 1700, onFertig);
    await fertig();
    antwort = () => json(409, { meldung: 'Inzwischen geändert – bitte neu laden' });
    await abgleich.uebernehmen('t1', ['TITEL']);
    expect(abgleich.veraltet).toBe(true);
    // «Neu laden»: frischen Stand holen, Treffer bleiben, Meldung weg.
    antwort = (a) =>
      a.pfad === '/api/verwaltung/buch/li_1/metadaten'
        ? json(200, { buchId: 'li_1', titel: 'x', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1900 })
        : json(200, {});
    await abgleich.neuLaden();
    expect(aufrufe.filter((a) => a.pfad === '/api/verwaltung/buch/li_1/metadaten')).toHaveLength(1);
    expect(abgleich.veraltet).toBe(false);
    expect(abgleich.fehler).toBeNull();
    expect(abgleich.ergebnis).toEqual({ art: 'fertig', treffer: [treffer] });
    // Erneut übernehmen: mit dem neuen Stand.
    await abgleich.uebernehmen('t1', ['TITEL']);
    const post = aufrufe.filter((a) => a.methode === 'POST');
    expect(post).toHaveLength(2);
    expect(JSON.parse(post[1].body!).stand).toBe(1900);
    expect(onFertig).toHaveBeenCalledWith(['TITEL']);
  });

  it('neuLadenFehlerBleibtVeraltet', async () => {
    abgleich.oeffnen(buch(), 1700);
    await fertig();
    antwort = () => json(409, { meldung: 'Inzwischen geändert – bitte neu laden' });
    await abgleich.uebernehmen('t1', ['TITEL']);
    antwort = () => Promise.reject(new TypeError('Failed to fetch'));
    await abgleich.neuLaden();
    expect(abgleich.veraltet).toBe(true);
    expect(abgleich.fehler).toBe('Server nicht erreichbar');
  });

  it('neuLadenNachSchliessenZaehltNicht', async () => {
    abgleich.oeffnen(buch(), 1700);
    await fertig();
    antwort = () => json(409, { meldung: 'Inzwischen geändert – bitte neu laden' });
    await abgleich.uebernehmen('t1', ['TITEL']);
    let loesen!: (r: Response) => void;
    antwort = () => new Promise<Response>((r) => (loesen = r));
    const lauf = abgleich.neuLaden();
    abgleich.schliessen();
    loesen(json(200, { buchId: 'li_1', titel: 'x', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1900 }));
    await lauf;
    expect(abgleich.buch).toBeNull();
    expect(abgleich.veraltet).toBe(false);
  });

  it('startenDoppelklickNurEinmal', async () => {
    gehe({ seite: 'verwaltung' }, undefined, true);
    let loesen!: (r: Response) => void;
    antwort = (a) =>
      a.pfad === '/api/verwaltung/buch/li_1/metadaten' ? new Promise<Response>((r) => (loesen = r)) : json(200, [treffer]);
    const erster = abgleichStarten(buch());
    const zweiter = abgleichStarten(buch());
    loesen(json(200, { buchId: 'li_1', titel: 'x', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1700 }));
    await Promise.all([erster, zweiter]);
    expect(aufrufe.filter((a) => a.pfad === '/api/verwaltung/buch/li_1/metadaten')).toHaveLength(1);
    expect(abgleich.buch?.id).toBe('li_1');
    // Nach dem Start ist die Sperre wieder offen.
    abgleich.schliessen();
    antwort = (a) =>
      a.pfad === '/api/verwaltung/buch/li_1/metadaten'
        ? json(200, { buchId: 'li_1', titel: 'x', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1701 })
        : json(200, [treffer]);
    await abgleichStarten(buch());
    expect(abgleich.buch?.id).toBe('li_1');
  });

  it('startenNachNavigationOeffnetNicht', async () => {
    gehe({ seite: 'buch', id: 'li_1' }, undefined, true);
    let loesen!: (r: Response) => void;
    antwort = (a) =>
      a.pfad === '/api/verwaltung/buch/li_1/metadaten' ? new Promise<Response>((r) => (loesen = r)) : json(200, [treffer]);
    const lauf = abgleichStarten(buch());
    // Seite verlassen, bevor der Stand da ist: kein Blatt über der neuen Seite.
    gehe({ seite: 'verwaltung' });
    loesen(json(200, { buchId: 'li_1', titel: 'x', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1700 }));
    await lauf;
    expect(abgleich.buch).toBeNull();
    expect(suchen()).toHaveLength(0);
  });

  it('ohneFelderKeinAufruf', async () => {
    abgleich.oeffnen(buch(), 1700);
    await fertig();
    await abgleich.uebernehmen('t1', []);
    expect(aufrufe.filter((a) => a.methode === 'POST')).toEqual([]);
  });
});
