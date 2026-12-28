import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, onAbgelaufen } from './api';
import { ApiFehler } from './fehler';

type Aufruf = { url: string; init: RequestInit };

let aufrufe: Aufruf[];
let antworten: (() => Response | Promise<Response>)[];

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** Nächste Antwort des fetch-Mocks; ohne Vorgabe kommt `{}` mit 200. */
function antworte(...a: (() => Response | Promise<Response>)[]) {
  antworten.push(...a);
}

async function fehlerVon(p: Promise<unknown>): Promise<ApiFehler> {
  try {
    await p;
  } catch (e) {
    expect(e).toBeInstanceOf(ApiFehler);
    return e as ApiFehler;
  }
  throw new Error('kein Fehler geworfen');
}

beforeEach(() => {
  aufrufe = [];
  antworten = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit = {}) => {
      aufrufe.push({ url, init });
      const naechste = antworten.shift();
      return naechste ? naechste() : json(200, {});
    }),
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('api', () => {
  it('sendetWebHeaderUndCookieModus', async () => {
    antworte(() => json(200, { benutzer: 'leser' }));
    expect(await api.anmelden('leser', 'geheim')).toEqual({ benutzer: 'leser' });
    antworte(() => new Response(null, { status: 204 }));
    await api.fortschrittSetzen('b1', { anteil: 0.5, locator: null }, { keepalive: true });

    const [anmelden, setzen] = aufrufe;
    expect(anmelden.url).toBe('/api/web/anmelden');
    expect(anmelden.init.method).toBe('POST');
    expect(JSON.parse(anmelden.init.body as string)).toEqual({ benutzer: 'leser', passwort: 'geheim' });
    expect(setzen.url).toBe('/api/buch/b1/fortschritt');
    expect(setzen.init.method).toBe('PUT');
    expect(setzen.init.keepalive).toBe(true);
    for (const a of aufrufe) {
      expect(a.init.credentials).toBe('same-origin');
      const h = new Headers(a.init.headers);
      expect(h.get('X-Liber-Web')).toBe('1');
      expect(h.get('Accept')).toBe('application/json');
      expect(h.get('Content-Type')).toBe('application/json');
      expect(h.get('Authorization')).toBeNull();
    }
  });

  it('nichtAngemeldet401WirdAbgelaufen', async () => {
    const rueckruf = vi.fn();
    const abmelden = onAbgelaufen(rueckruf);
    antworte(() => json(401, { meldung: 'Anmeldung fehlt' }));
    const f = await fehlerVon(api.weiter());
    expect(f.art).toBe('abgelaufen');
    expect(rueckruf).toHaveBeenCalledTimes(1);

    // Falsches Passwort bei der Anmeldung ist keine abgelaufene Sitzung.
    antworte(() => json(401, { meldung: 'Benutzername oder Passwort falsch' }));
    const g = await fehlerVon(api.anmelden('leser', 'falsch'));
    expect(g.art).toBe('server');
    expect(g.message).toBe('Benutzername oder Passwort falsch');
    expect(rueckruf).toHaveBeenCalledTimes(1);

    abmelden();
    antworte(() => json(401, {}));
    await fehlerVon(api.weiter());
    expect(rueckruf).toHaveBeenCalledTimes(1);
  });

  it('gateway502OhneFehlerNichtErreichbar', async () => {
    antworte(() => new Response('<html>Bad Gateway</html>', { status: 502, headers: { 'Content-Type': 'text/html' } }));
    expect((await fehlerVon(api.bibliothek())).art).toBe('nichtErreichbar');
    antworte(() => new Response(null, { status: 504 }));
    expect((await fehlerVon(api.bibliothek())).art).toBe('nichtErreichbar');
    antworte(() => Promise.reject(new TypeError('Failed to fetch')));
    expect((await fehlerVon(api.bibliothek())).art).toBe('nichtErreichbar');
  });

  it('gateway502MitFehlerZeigtMeldung', async () => {
    antworte(() => json(502, { meldung: 'Audiobookshelf antwortet nicht' }));
    const f = await fehlerVon(api.weiter());
    expect(f.art).toBe('server');
    expect(f.message).toBe('Audiobookshelf antwortet nicht');

    antworte(() => new Response('kaputt', { status: 500 }));
    const g = await fehlerVon(api.weiter());
    expect(g.art).toBe('server');
    expect(g.message).toBe('Fehler 500');

    antworte(() => new Response('<!doctype html>', { status: 200, headers: { 'Content-Type': 'text/html' } }));
    const h = await fehlerVon(api.weiter());
    expect(h.art).toBe('server');
    expect(h.message).toBe('Unerwartete Antwort vom Server');
  });

  it('konfliktMitBuchIdSchonVorhanden', async () => {
    antworte(() => json(409, { meldung: 'Schon in deiner Bibliothek', buchId: 'b7' }));
    const f = await fehlerVon(api.anfordern({ quelleId: 'q:1', art: 'BUCH', warnungOk: true }));
    expect(f.art).toBe('schonVorhanden');
    expect(f.buchId).toBe('b7');
    // Auch der vorhandene Fall trägt den Status, damit Aufrufer 409 einheitlich prüfen können.
    expect(f.status).toBe(409);

    antworte(() => json(409, { meldung: 'Läuft schon' }));
    const g = await fehlerVon(api.anfordern({ quelleId: 'q:1', art: 'BUCH' }));
    expect(g.art).toBe('server');
    expect(g.message).toBe('Läuft schon');
    expect(g.status).toBe(409);
  });

  it('fortschritt204Null', async () => {
    antworte(() => new Response(null, { status: 204 }));
    expect(await api.fortschritt('b1')).toBeNull();
    const f = { buchId: 'b1', anteil: 0.3, locator: null, fertig: false, aktualisiert: 1, sekunden: null };
    antworte(() => json(200, f));
    expect(await api.fortschritt('b1')).toEqual(f);
    expect(aufrufe[0].url).toBe('/api/buch/b1/fortschritt');
  });

  it('suchtextKodiert', async () => {
    antworte(() => json(200, { bibliothek: [], quellen: [], quellenHinweis: null }));
    await api.suche('Kafka & Söhne #1 ?');
    expect(aufrufe[0].url).toBe('/api/suche?q=Kafka%20%26%20S%C3%B6hne%20%231%20%3F');
  });

  it('angeboteMitLangemTimeout', async () => {
    const zeitlimit = vi.spyOn(AbortSignal, 'timeout');
    antworte(() => json(200, []));
    await api.angebote('hardcover:1 2', 'HOERBUCH');
    expect(aufrufe[0].url).toBe('/api/quelle/angebote?quelleId=hardcover%3A1%202&art=HOERBUCH');
    expect(zeitlimit).toHaveBeenCalledWith(150_000);
    expect(aufrufe[0].init.signal).toBeInstanceOf(AbortSignal);

    antworte(() => json(200, {}));
    await api.anfordern({ quelleId: 'q:1', art: 'BUCH' });
    expect(zeitlimit).toHaveBeenCalledTimes(2);
    expect(aufrufe[1].init.signal).toBeInstanceOf(AbortSignal);

    // Gewöhnliche Aufrufe bleiben ohne langes Zeitlimit.
    await api.weiter();
    expect(zeitlimit).toHaveBeenCalledTimes(2);
    zeitlimit.mockRestore();
  });

  it('keinAufrufAusserhalbApi', async () => {
    const id = '../x y/ä';
    const rufe: (() => Promise<unknown>)[] = [
      () => api.anmelden('a', 'b'),
      () => api.abmelden(),
      () => api.ich(),
      () => api.bibliothek(),
      () => api.bibliothek('hoerbuecher'),
      () => api.weiter(),
      () => api.buch(id),
      () => api.buchLoeschen(id),
      () => api.falschesBuch(id),
      () => api.fortschritt(id),
      () => api.fortschrittSetzen(id, { anteil: 1, locator: null, fertig: true }),
      () => api.comicInhalt(id),
      () => api.hoerbuch(id),
      () => api.suche('x'),
      () => api.angebote('q:1', 'BUCH'),
      () => api.anfordern({ quelleId: 'q:1', art: 'BUCH' }),
      () => api.vorschlaege(),
      () => api.verlauf(),
      () => api.genres(),
      () => api.genresSetzen(['krimi']),
      () => api.anfragen(),
      () => api.nochmals(3),
      () => api.rechte(),
      () => api.uebersicht(),
      () => api.scan(),
      () => api.eintragEntfernen(id, 'FEHLT'),
      () => api.metadaten(id),
      () => api.metadatenSetzen(id, { titel: 't', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1 }),
      () => api.coverHochladen(id, new Blob([new Uint8Array([0xff, 0xd8, 0xff])], { type: 'image/jpeg' })),
      () => api.treffer(id, 'google', 't', 'a'),
      () => api.abgleichen(id, { trefferId: 't', felder: ['TITEL'], stand: 1 }),
    ];
    for (const r of rufe) await r();
    const urls = [
      ...aufrufe.map((a) => a.url),
      api.coverUrl(id),
      api.seitenUrl(id, 2, 'klein'),
      api.spurUrl(id, 0),
      api.dateiUrl(id),
      api.pubManifestUrl(id),
      api.trefferCoverUrl(id),
    ];
    expect(aufrufe).toHaveLength(rufe.length);
    for (const u of urls) {
      expect(u.startsWith('/api/'), u).toBe(true);
      // Kein Pfadsegment aus der ID: auch eine böse ID bleibt ein einziges Segment.
      expect(new URL(u, 'http://liber.test').pathname.startsWith('/api/'), u).toBe(true);
      expect(u).not.toContain('/../');
    }
    expect(api.pubManifestUrl('b1')).toBe('/api/buch/b1/pub/manifest.json');
    expect(api.seitenUrl('b1', 2, 'klein')).toBe('/api/buch/b1/comic/seite/2?groesse=klein');
    expect(api.spurUrl('b1', 3)).toBe('/api/buch/b1/spur/3');
    expect(api.coverUrl('b1')).toBe('/api/buch/b1/cover');
    expect(api.dateiUrl('b1')).toBe('/api/buch/b1/datei');
  });

  it('punktSegmenteBleibenImSegment', async () => {
    // encodeURIComponent lässt «.» stehen, und der URL-Parser behandelt «..», aber auch «%2E%2E»
    // als Punktsegment: /api/buch/../fortschritt würde zu /api/fortschritt.
    for (const id of ['.', '..']) {
      aufrufe = [];
      await api.buch(id);
      await api.fortschritt(id);
      await api.buchLoeschen(id);
      const urls = [...aufrufe.map((a) => a.url), api.coverUrl(id), api.seitenUrl(id, 0), api.pubManifestUrl(id)];
      for (const u of urls) {
        const pfad = new URL(u, 'http://liber.test').pathname;
        expect(pfad.startsWith('/api/buch/'), u).toBe(true);
        // Das ID-Segment ist noch da (drittes Segment, nicht leer, kein Punktsegment).
        const segment = pfad.split('/')[3];
        expect(segment, u).toBeTruthy();
        expect(['.', '..'].includes(decodeURIComponent(segment)), u).toBe(false);
      }
      expect(new URL(aufrufe[1].url, 'http://liber.test').pathname.endsWith('/fortschritt')).toBe(true);
    }
    // Gewöhnliche IDs mit Punkt bleiben unverändert.
    expect(api.coverUrl('a.b')).toBe('/api/buch/a.b/cover');
  });

  it('coverHochladenSendetBlobMitTypUndWebHeader', async () => {
    const datei = new Blob([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], { type: 'image/png' });
    antworte(() => new Response(null, { status: 204 }));
    await api.coverHochladen('li_1', datei);
    expect(aufrufe).toHaveLength(1);
    const [a] = aufrufe;
    expect(a.url).toBe('/api/verwaltung/buch/li_1/cover');
    expect(a.init.method).toBe('PUT');
    expect(a.init.credentials).toBe('same-origin');
    // Der rohe Blob geht als Body, nicht als JSON.
    expect(a.init.body).toBe(datei);
    const h = new Headers(a.init.headers);
    expect(h.get('Content-Type')).toBe('image/png');
    expect(h.get('X-Liber-Web')).toBe('1');
    expect(h.get('Authorization')).toBeNull();
  });

  it('eintragEntfernenMitGrund', async () => {
    antworte(() => new Response(null, { status: 204 }), () => new Response(null, { status: 204 }));
    await api.eintragEntfernen('li_1', 'FEHLT');
    await api.eintragEntfernen('li_2', 'DOPPELT');
    expect(aufrufe.map((a) => [a.init.method, a.url])).toEqual([
      ['DELETE', '/api/verwaltung/eintrag/li_1?grund=fehlt'],
      ['DELETE', '/api/verwaltung/eintrag/li_2?grund=doppelt'],
    ]);
    // 403 trägt den Status mit (die Oberfläche lädt dann die Rechte neu).
    antworte(() => json(403, { meldung: 'Keine Berechtigung' }));
    const f = await fehlerVon(api.eintragEntfernen('li_1', 'FEHLT'));
    expect(f.message).toBe('Keine Berechtigung');
    expect(f.status).toBe(403);
  });

  it('trefferSucheKodiert', async () => {
    antworte(() => json(200, []));
    await api.treffer('li_1', 'audible.de', 'Der Process & Co', 'Kafka');
    expect(aufrufe[0].url).toBe(
      '/api/verwaltung/buch/li_1/treffer?anbieter=audible.de&titel=Der+Process+%26+Co&autor=Kafka',
    );
    expect(api.trefferCoverUrl('abc_-1')).toBe('/api/verwaltung/treffer/abc_-1/cover');
  });

  it('rueckrufFehlerStopptAndereNicht', async () => {
    const zweiter = vi.fn();
    const weg1 = onAbgelaufen(() => {
      throw new Error('kaputt');
    });
    const weg2 = onAbgelaufen(zweiter);
    antworte(() => json(401, {}));
    const f = await fehlerVon(api.weiter());
    expect(f.art).toBe('abgelaufen');
    expect(zweiter).toHaveBeenCalledTimes(1);
    weg1();
    weg2();
  });
});
