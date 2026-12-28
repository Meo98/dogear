import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import Bibliothek from './Bibliothek.svelte';
import { gehe } from '../lib/router';
import type { BuchKurz } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const buch = (id: string, titel: string, hinzugefuegt: number, format: BuchKurz['format'] = 'EPUB'): BuchKurz => ({
  id,
  titel,
  autor: null,
  reihe: null,
  format,
  hinzugefuegt,
  fortschritt: null,
  dauerSekunden: null,
});

let liste: () => Response;
let aufrufe: string[];

beforeEach(() => {
  gehe({ seite: 'bibliothek' }, undefined, true);
  aufrufe = [];
  liste = () => json(200, [buch('a', 'Alt', 1), buch('c', 'Neu', 3), buch('b', 'Mitte', 2)]);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string) => {
      aufrufe.push(pfad);
      if (pfad.startsWith('/api/bibliothek')) return liste();
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('Bibliothek', () => {
  it('filterSetztTypInUrl', async () => {
    render(Bibliothek);
    expect(await screen.findByText('Neu')).toBeTruthy();
    expect(aufrufe).toEqual(['/api/bibliothek']);
    expect(screen.getByRole('button', { name: 'Alle' }).getAttribute('aria-pressed')).toBe('true');

    await fireEvent.click(screen.getByRole('button', { name: 'Hörbücher' }));
    expect(location.pathname + location.search).toBe('/bibliothek?typ=hoerbuecher');
    await vi.waitFor(() => expect(aufrufe).toEqual(['/api/bibliothek', '/api/bibliothek?typ=hoerbuecher']));
    expect(screen.getByRole('button', { name: 'Hörbücher' }).getAttribute('aria-pressed')).toBe('true');

    await fireEvent.click(screen.getByRole('button', { name: 'Bücher' }));
    expect(location.search).toBe('?typ=buecher');
    await vi.waitFor(() => expect(aufrufe.at(-1)).toBe('/api/bibliothek?typ=buecher'));

    await fireEvent.click(screen.getByRole('button', { name: 'Alle' }));
    expect(location.search).toBe('');
    await vi.waitFor(() => expect(aufrufe.at(-1)).toBe('/api/bibliothek'));
  });

  it('typAusUrlBeimStart', async () => {
    gehe({ seite: 'bibliothek', typ: 'buecher' }, undefined, true);
    render(Bibliothek);
    await vi.waitFor(() => expect(aufrufe).toEqual(['/api/bibliothek?typ=buecher']));
    expect(screen.getByRole('button', { name: 'Bücher' }).getAttribute('aria-pressed')).toBe('true');
  });

  it('rasterSortiert', async () => {
    render(Bibliothek);
    await screen.findByText('Neu');
    const links = screen.getAllByRole('link').map((a) => a.getAttribute('href'));
    expect(links).toEqual(['/buch/c', '/buch/b', '/buch/a']);
  });

  it('leerText', async () => {
    liste = () => json(200, []);
    render(Bibliothek);
    expect(await screen.findByText('Noch keine Bücher')).toBeTruthy();
  });

  it('fehlerZeigtNochmals', async () => {
    liste = () => json(500, { meldung: 'ABS kaputt' });
    render(Bibliothek);
    expect(await screen.findByText('ABS kaputt')).toBeTruthy();
    liste = () => json(200, [buch('a', 'Alt', 1)]);
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByText('Alt')).toBeTruthy();
  });
});
