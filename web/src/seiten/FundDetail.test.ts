import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import FundDetail from './FundDetail.svelte';
import { gehe, route } from '../lib/router';
import { anforderer } from '../suche/anforderer.svelte';
import type { Fund } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const fund: Fund = {
  quelleId: 'hardcover:7',
  titel: 'Das Schloss',
  autoren: ['Franz Kafka', 'Max Brod'],
  coverUrl: '/api/quelle/cover?u=1',
  jahr: 1926,
  beschreibung: '<p>Ein <b>Roman</b>.<img src=x onerror="alert(1)"></p>',
  reihe: 'Romane',
  reihenNummer: 2,
};

let aufrufe: { pfad: string; methode: string }[];

beforeEach(() => {
  anforderer.zuruecksetzen();
  aufrufe = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      aufrufe.push({ pfad, methode: init.method ?? 'GET' });
      return json(200, []);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('FundDetail', () => {
  it('ohneZustandZurSuche', async () => {
    gehe({ seite: 'fund' }, undefined, true);
    render(FundDetail);
    await vi.waitFor(() => expect(route.ziel).toEqual({ seite: 'suche' }));
    expect(location.pathname).toBe('/suche');
    expect(aufrufe).toEqual([]);
  });

  it('zeigtFund', async () => {
    gehe({ seite: 'fund' }, fund, true);
    const { container } = render(FundDetail);
    expect(screen.getByRole('heading', { name: 'Das Schloss' })).toBeTruthy();
    expect(screen.getByText('Franz Kafka, Max Brod')).toBeTruthy();
    expect(screen.getByText('Romane · Band 2 · 1926')).toBeTruthy();
    expect(screen.getByText('Ein Roman.')).toBeTruthy();
    expect(container.innerHTML).not.toContain('onerror');
    expect(screen.getByRole('button', { name: 'Buch anfordern' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Hörbuch anfordern' })).toBeTruthy();
    // Kein Server-Aufruf beim Öffnen (wie FundDetailScreen).
    expect(aufrufe).toEqual([]);
  });

  it('andereVersionOeffnetBlatt', async () => {
    gehe({ seite: 'fund' }, fund, true);
    render(FundDetail);
    await fireEvent.click(screen.getByRole('button', { name: 'Andere Version' }));
    expect(anforderer.blatt?.fund).toEqual(fund);
    expect(anforderer.blatt?.art).toBe('BUCH');
    await vi.waitFor(() =>
      expect(aufrufe).toEqual([{ pfad: '/api/quelle/angebote?quelleId=hardcover%3A7&art=BUCH', methode: 'GET' }]),
    );
  });
});
