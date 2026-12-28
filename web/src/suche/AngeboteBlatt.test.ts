import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import AngeboteBlatt from './AngeboteBlatt.svelte';
import VorhandenDialog from './VorhandenDialog.svelte';
import { anforderer } from './anforderer.svelte';
import { route } from '../lib/router';
import type { Angebot, Fund } from '../lib/api/modelle';

// Nur fetch-Mock: kein echtes POST /api/anfragen.

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const fund: Fund = {
  quelleId: 'hardcover:7',
  titel: 'Das Schloss',
  autoren: [],
  coverUrl: null,
  jahr: null,
  beschreibung: null,
  reihe: null,
  reihenNummer: null,
};

const angebot: Angebot = {
  angebotId: 'a1',
  format: 'epub',
  groesse: 12_345_678,
  quelle: 'Indexer',
  art: 'BUCH',
  titel: 'Kafka - Das Schloss (1926)',
};

let angebote: () => Response | Promise<Response>;
let anfordern: () => Response;
let posts: string[];

beforeEach(() => {
  anforderer.zuruecksetzen();
  posts = [];
  angebote = () => json(200, [angebot]);
  anfordern = () => json(200, { id: 1 });
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      if (init.method === 'POST') {
        posts.push(init.body as string);
        return anfordern();
      }
      if (pfad.startsWith('/api/quelle/angebote')) return angebote();
      return json(404, { meldung: 'unbekannt', buchId: null });
    }),
  );
});

afterEach(() => {
  cleanup();
  anforderer.zuruecksetzen();
  vi.unstubAllGlobals();
});

describe('AngeboteBlatt', () => {
  it('zeigtAngeboteUndFordertGewaehltesAn', async () => {
    render(AngeboteBlatt);
    void anforderer.blattOeffnen(fund);
    expect(await screen.findByText('Kafka - Das Schloss (1926)')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Das Schloss' })).toBeTruthy();
    expect(screen.getByText('EPUB · 12.3 MB · Indexer')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Buch' }).getAttribute('aria-pressed')).toBe('true');
    await fireEvent.click(screen.getByRole('button', { name: /Kafka - Das Schloss/ }));
    expect(anforderer.blatt).toBeNull();
    await vi.waitFor(() => expect(posts).toHaveLength(1));
    expect(JSON.parse(posts[0])).toMatchObject({ quelleId: 'hardcover:7', art: 'BUCH', angebotId: 'a1', warnungOk: true });
  });

  it('ladeHinweisLeerUndNochmals', async () => {
    let freigeben!: (r: Response) => void;
    angebote = () => new Promise((r) => (freigeben = r));
    render(AngeboteBlatt);
    void anforderer.blattOeffnen(fund, 'HOERBUCH');
    expect(await screen.findByText('Suche in den Quellen … das kann eine Minute dauern')).toBeTruthy();
    await vi.waitFor(() => expect(freigeben).toBeTypeOf('function'));
    freigeben(json(200, []));
    expect(await screen.findByText('Keine Angebote gefunden.')).toBeTruthy();
    angebote = () => json(503, { meldung: 'Quellen gerade nicht erreichbar', buchId: null });
    await fireEvent.click(screen.getByRole('button', { name: 'Buch' }));
    expect(await screen.findByText('Quellen gerade nicht erreichbar')).toBeTruthy();
    angebote = () => json(200, [angebot]);
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByText('Kafka - Das Schloss (1926)')).toBeTruthy();
  });
});

describe('VorhandenDialog', () => {
  it('oeffnenFuehrtZumBuch', async () => {
    anfordern = () => json(409, { meldung: 'Schon in deiner Bibliothek', buchId: 'li_9' });
    render(VorhandenDialog);
    await anforderer.anfordern(fund, 'BUCH');
    expect(await screen.findByRole('heading', { name: 'Schon in deiner Bibliothek' })).toBeTruthy();
    expect(
      screen.getByText('«Das Schloss» liegt schon in deiner Bibliothek. Öffnen oder trotzdem anfordern?'),
    ).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'Öffnen' }));
    expect(route.ziel).toEqual({ seite: 'buch', id: 'li_9' });
    expect(anforderer.schonVorhanden).toBeNull();
  });

  it('trotzdemAnfordernSendetTrotzdem', async () => {
    anfordern = () => json(409, { meldung: 'Schon in deiner Bibliothek', buchId: 'li_9' });
    render(VorhandenDialog);
    await anforderer.anfordern(fund, 'BUCH');
    anfordern = () => json(200, { id: 1 });
    await fireEvent.click(await screen.findByRole('button', { name: 'Trotzdem anfordern' }));
    await vi.waitFor(() => expect(posts).toHaveLength(2));
    expect(JSON.parse(posts[1])).toMatchObject({ trotzdem: true, warnungOk: true });
  });
});
