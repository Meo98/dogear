import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import Genres from './Genres.svelte';
import { gehe, route } from '../lib/router';
import type { GenreWahl } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const wahl = (schluessel: string, name: string, gewaehlt = false, ausLesen = false): GenreWahl => ({
  schluessel,
  name,
  gewaehlt,
  ausLesen,
});

let genres: GenreWahl[];
let puts: { pfad: string; body: string }[];

beforeEach(() => {
  gehe({ seite: 'genres' });
  puts = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init?: RequestInit) => {
      if (pfad === '/api/genres' && init?.method === 'PUT') {
        puts.push({ pfad, body: String(init.body) });
        return new Response(null, { status: 204 });
      }
      if (pfad === '/api/genres') return json(200, genres);
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const chip = (name: string | RegExp) => screen.getByRole('button', { name });

describe('Genres', () => {
  it('umschaltenUndSpeichern', async () => {
    genres = [wahl('krimi', 'Krimi', true, true), wahl('fantasy', 'Fantasy'), wahl('liebe', 'Liebe')];
    render(Genres);
    expect(await screen.findByRole('heading', { name: 'Lieblingsgenres' })).toBeTruthy();
    expect(await screen.findByText('Wähle, wovon du mehr sehen willst.')).toBeTruthy();
    expect(chip(/Krimi · aus deinem Lesen/).getAttribute('aria-pressed')).toBe('true');
    // Krimi ab-, Fantasy und wieder Krimi anwählen: Rangfolge = Reihenfolge der Wahl.
    await fireEvent.click(chip(/Krimi/));
    expect(chip(/Krimi/).getAttribute('aria-pressed')).toBe('false');
    await fireEvent.click(chip('Fantasy'));
    await fireEvent.click(chip(/Krimi/));
    expect(screen.getByText('2 von 8 gewählt')).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    await vi.waitFor(() => expect(route.ziel).toEqual({ seite: 'start' }));
    expect(puts).toEqual([{ pfad: '/api/genres', body: '{"schluessel":["fantasy","krimi"]}' }]);
  });

  it('hoechstensAcht', async () => {
    genres = Array.from({ length: 10 }, (_, i) => wahl(`g${i}`, `Genre ${i}`, i < 7));
    render(Genres);
    await screen.findByText('7 von 8 gewählt');
    expect((chip('Genre 8') as HTMLButtonElement).disabled).toBe(false);
    await fireEvent.click(chip('Genre 8'));
    expect(screen.getByText('8 von 8 gewählt')).toBeTruthy();
    // Übrige gesperrt, gewählte bleiben zum Abwählen offen.
    expect((chip('Genre 9') as HTMLButtonElement).disabled).toBe(true);
    expect((chip('Genre 0') as HTMLButtonElement).disabled).toBe(false);
    await fireEvent.click(chip('Genre 9'));
    expect(chip('Genre 9').getAttribute('aria-pressed')).toBe('false');
    await fireEvent.click(chip('Genre 0'));
    expect((chip('Genre 9') as HTMLButtonElement).disabled).toBe(false);
  });

  it('speichernFehlerBleibtAufSeite', async () => {
    genres = [wahl('krimi', 'Krimi')];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_pfad: string, init?: RequestInit) =>
        init?.method === 'PUT' ? json(500, { meldung: 'Speichern ging nicht' }) : json(200, genres),
      ),
    );
    render(Genres);
    await fireEvent.click(await screen.findByRole('button', { name: 'Krimi' }));
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    expect(await screen.findByText('Speichern ging nicht')).toBeTruthy();
    expect(route.ziel).toEqual({ seite: 'genres' });
  });

  it('doppelterSchluesselStuerztNicht', async () => {
    // Ein doppelter Schlüssel vom Server liess den keyed each-Block abstürzen.
    genres = [wahl('krimi', 'Krimi', true), wahl('krimi', 'Krimi', true), wahl('fantasy', 'Fantasy')];
    render(Genres);
    expect(await screen.findAllByRole('button', { name: 'Krimi' })).toHaveLength(2);
    expect(screen.getByText('1 von 8 gewählt')).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    await vi.waitFor(() => expect(puts).toEqual([{ pfad: '/api/genres', body: '{"schluessel":["krimi"]}' }]));
  });
});

