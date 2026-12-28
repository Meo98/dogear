import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/svelte';
import { anforderer, ANGEFORDERT_MELDUNG } from './anforderer.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import type { Fund } from '../lib/api/modelle';

// Nur gegen den fetch-Mock: nie ein echtes POST /api/anfragen (würde Shelfmark laden lassen).

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const fund: Fund = {
  quelleId: 'hardcover:7',
  titel: 'Der Process',
  autoren: ['Franz Kafka'],
  coverUrl: null,
  jahr: 1925,
  beschreibung: null,
  reihe: null,
  reihenNummer: null,
};

const anfrage = {
  id: 1,
  quelleId: 'hardcover:7',
  titel: 'Der Process',
  autoren: ['Franz Kafka'],
  art: 'BUCH',
  stand: 'WARTET',
  fortschritt: null,
  meldung: null,
  buchId: null,
  erstellt: 1,
  nochmalsMoeglich: false,
};

type Aufruf = { pfad: string; methode: string; body?: string; signal?: AbortSignal | null };
let aufrufe: Aufruf[];
let antwort: (a: Aufruf) => Response | Promise<Response>;

beforeEach(() => {
  anforderer.zuruecksetzen();
  aufrufe = [];
  antwort = (a) => (a.pfad === '/api/anfragen' ? json(200, anfrage) : json(200, []));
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
  cleanup();
  vi.unstubAllGlobals();
});

const posts = () => aufrufe.filter((a) => a.methode === 'POST');

describe('anforderer', () => {
  it('sendetWarnungOk', async () => {
    await anforderer.anfordern(fund, 'BUCH');
    expect(posts()).toHaveLength(1);
    expect(posts()[0].pfad).toBe('/api/anfragen');
    expect(JSON.parse(posts()[0].body!)).toEqual({
      quelleId: 'hardcover:7',
      art: 'BUCH',
      angebotId: null,
      trotzdem: false,
      warnungOk: true,
    });
    expect(anforderer.angefordert.has('hardcover:7|BUCH')).toBe(true);
  });

  it('doppelklickNurEinAufruf', async () => {
    let freigeben!: () => void;
    antwort = () => new Promise((r) => (freigeben = () => r(json(200, anfrage))));
    const erster = anforderer.anfordern(fund, 'BUCH');
    const zweiter = anforderer.anfordern(fund, 'BUCH');
    expect(anforderer.anfordernd.has('hardcover:7|BUCH')).toBe(true);
    await zweiter;
    await vi.waitFor(() => expect(freigeben).toBeTypeOf('function'));
    freigeben();
    await erster;
    expect(posts()).toHaveLength(1);
    expect(anforderer.anfordernd.size).toBe(0);
    // Eine andere Art desselben Funds ist ein eigener Schlüssel.
    antwort = () => json(200, anfrage);
    await anforderer.anfordern(fund, 'HOERBUCH');
    expect(posts()).toHaveLength(2);
  });

  it('konflikt409OeffnetVorhandenDialog', async () => {
    antwort = () => json(409, { meldung: 'Schon in deiner Bibliothek', buchId: 'li_9' });
    await anforderer.anfordern(fund, 'HOERBUCH', 'a1');
    expect(anforderer.schonVorhanden).toEqual({ buchId: 'li_9', fund, art: 'HOERBUCH', angebotId: 'a1' });
    expect(anforderer.angefordert.size).toBe(0);
  });

  it('konflikt409OhneBuchZeigtServerMeldung', async () => {
    render(Meldung);
    antwort = () => json(409, { meldung: 'Diese Version hast du als falsch markiert', buchId: null });
    await anforderer.anfordern(fund, 'BUCH', 'a1');
    expect(anforderer.schonVorhanden).toBeNull();
    expect(screen.getByText('Diese Version hast du als falsch markiert')).toBeTruthy();
  });

  it('trotzdemSendetTrotzdem', async () => {
    antwort = () => json(409, { meldung: 'Schon in deiner Bibliothek', buchId: 'li_9' });
    await anforderer.anfordern(fund, 'BUCH', 'a1');
    antwort = () => json(200, anfrage);
    await anforderer.trotzdemAnfordern();
    expect(anforderer.schonVorhanden).toBeNull();
    expect(posts()).toHaveLength(2);
    expect(JSON.parse(posts()[1].body!)).toEqual({
      quelleId: 'hardcover:7',
      art: 'BUCH',
      angebotId: 'a1',
      trotzdem: true,
      warnungOk: true,
    });
    expect(anforderer.angefordert.has('hardcover:7|BUCH')).toBe(true);
  });

  it('blattArtWechselLaedtNeu', async () => {
    const angebot = { angebotId: 'x', format: 'epub', groesse: 1, quelle: 'q', art: 'BUCH', titel: 't' };
    antwort = () => json(200, [angebot]);
    await anforderer.blattOeffnen(fund);
    expect(anforderer.blatt?.art).toBe('BUCH');
    expect(anforderer.blatt?.angebote).toEqual({ art: 'fertig', wert: [angebot] });
    await anforderer.blattArt('BUCH'); // gleiche Art: kein neuer Aufruf
    expect(aufrufe).toHaveLength(1);
    await anforderer.blattArt('HOERBUCH');
    expect(aufrufe.map((a) => a.pfad)).toEqual([
      '/api/quelle/angebote?quelleId=hardcover%3A7&art=BUCH',
      '/api/quelle/angebote?quelleId=hardcover%3A7&art=HOERBUCH',
    ]);
    expect(anforderer.blatt?.art).toBe('HOERBUCH');
    antwort = () => json(503, { meldung: 'Quellen gerade nicht erreichbar', buchId: null });
    await anforderer.blattNochmals();
    expect(anforderer.blatt?.angebote).toEqual({ art: 'fehler', text: 'Quellen gerade nicht erreichbar' });
  });

  it('blattSchliessenBrichtAb', async () => {
    // Hängt, bis die Anfrage abgebrochen wird (wie eine lange Indexer-Suche).
    antwort = (a) =>
      new Promise((_, nein) => a.signal?.addEventListener('abort', () => nein(new DOMException('weg', 'AbortError'))));
    const laeuft = anforderer.blattOeffnen(fund);
    expect(anforderer.blatt?.angebote).toEqual({ art: 'laedt' });
    await vi.waitFor(() => expect(aufrufe).toHaveLength(1));
    anforderer.blattSchliessen();
    expect(aufrufe[0].signal?.aborted).toBe(true);
    await laeuft;
    expect(anforderer.blatt).toBeNull();
  });

  it('erfolgMeldung', async () => {
    render(Meldung);
    await anforderer.anfordern(fund, 'BUCH');
    expect(screen.getByText(ANGEFORDERT_MELDUNG)).toBeTruthy();
    expect(ANGEFORDERT_MELDUNG).toBe('Angefordert – du findest es unter Meine Anfragen');
  });
});
