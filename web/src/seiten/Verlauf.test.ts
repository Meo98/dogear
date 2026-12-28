import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import Verlauf from './Verlauf.svelte';
import { gehe } from '../lib/router';
import type { BuchKurz, VerlaufEintrag } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

// Ortszeit Europe/Zurich (vite.config.ts): 12:00 UTC liegt sicher im selben Tag.
const tag = (iso: string) => Date.parse(`${iso}T12:00:00Z`);

const buch = (id: string, titel: string, extra: Partial<BuchKurz> = {}): BuchKurz => ({
  id,
  titel,
  autor: null,
  reihe: null,
  format: 'EPUB',
  hinzugefuegt: 1,
  fortschritt: null,
  dauerSekunden: null,
  ...extra,
});

const eintrag = (b: BuchKurz, zuletzt: number, fertigAm: number | null = null): VerlaufEintrag => ({
  buch: b,
  zuletzt,
  fertigAm,
});

let verlauf: () => Response;
let aufrufe: string[];

beforeEach(() => {
  gehe({ seite: 'verlauf' }, undefined, true);
  aufrufe = [];
  verlauf = () => json(200, []);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      // Nur GET erlaubt: Verlauf und Anfragen schicken beim Anzeigen nichts ab.
      expect(init.method ?? 'GET').toBe('GET');
      aufrufe.push(pfad);
      if (pfad === '/api/verlauf') return verlauf();
      if (pfad === '/api/anfragen') return json(200, []);
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

/** Titel der Zeilen eines Abschnitts in Anzeigereihenfolge. */
const titelIn = (name: string) =>
  [...screen.getByRole('region', { name }).querySelectorAll('.titel')].map((e) => e.textContent);

describe('Verlauf', () => {
  it('trenntZuletztUndAbgeschlossen', async () => {
    verlauf = () =>
      json(200, [
        eintrag(buch('a', 'Älter', { fortschritt: 0.37 }), tag('2026-12-20')),
        eintrag(buch('f', 'Fertig', { fortschritt: 1 }), tag('2026-12-21'), tag('2026-12-20')),
        eintrag(
          buch('h', 'Hörbuch', { format: 'HOERBUCH', fortschritt: 0.5, dauerSekunden: 4 * 3600 + 28 * 60 }),
          tag('2026-12-26'),
        ),
      ]);
    render(Verlauf);
    expect(await screen.findByText('Hörbuch')).toBeTruthy();
    // Zuletzt: nach `zuletzt` absteigend.
    expect(titelIn('Zuletzt')).toEqual(['Hörbuch', 'Älter']);
    expect(titelIn('Abgeschlossen')).toEqual(['Fertig']);
    expect(screen.getByText('2:14 h übrig · zuletzt 26.12.2026')).toBeTruthy();
    expect(screen.getByText('37 % · zuletzt 20.12.2026')).toBeTruthy();
    expect(screen.getByText('Abgeschlossen am 20.12.2026')).toBeTruthy();
    const links = screen.getAllByRole('link').map((a) => a.getAttribute('href'));
    expect(links).toEqual(['/buch/h', '/buch/a', '/buch/f']);
  });

  it('abgeschlosseneNachDatum', async () => {
    verlauf = () =>
      json(200, [
        eintrag(buch('x', 'Mitte'), tag('2026-12-27'), tag('2026-11-02')),
        eintrag(buch('y', 'Neu'), tag('2026-12-01'), tag('2026-12-24')),
        eintrag(buch('z', 'Alt'), tag('2026-12-28'), tag('2026-01-15')),
      ]);
    render(Verlauf);
    await screen.findByText('Neu');
    expect(titelIn('Abgeschlossen')).toEqual(['Neu', 'Mitte', 'Alt']);
    // Ohne Angefangenes kein Abschnitt «Zuletzt».
    expect(screen.queryByRole('region', { name: 'Zuletzt' })).toBeNull();
  });

  it('leerText', async () => {
    render(Verlauf);
    expect(await screen.findByText('Noch nichts gelesen oder gehört')).toBeTruthy();
  });

  it('reiterInUrl', async () => {
    render(Verlauf);
    const gelesen = screen.getByRole('tab', { name: 'Gelesen & gehört' });
    const anfragen = screen.getByRole('tab', { name: 'Meine Anfragen' });
    expect(gelesen.getAttribute('aria-selected')).toBe('true');
    await vi.waitFor(() => expect(aufrufe).toEqual(['/api/verlauf']));

    await fireEvent.click(anfragen);
    expect(location.pathname).toBe('/verlauf/anfragen');
    expect(anfragen.getAttribute('aria-selected')).toBe('true');
    expect(await screen.findByText(/Noch keine Anfragen/)).toBeTruthy();
    expect(aufrufe).toContain('/api/anfragen');

    await fireEvent.click(gelesen);
    expect(location.pathname).toBe('/verlauf');
    expect(await screen.findByText('Noch nichts gelesen oder gehört')).toBeTruthy();
  });

  it('reiterAusUrlBeimStart', async () => {
    gehe({ seite: 'verlauf', reiter: 'anfragen' }, undefined, true);
    render(Verlauf);
    expect(screen.getByRole('tab', { name: 'Meine Anfragen' }).getAttribute('aria-selected')).toBe('true');
    await vi.waitFor(() => expect(aufrufe).toEqual(['/api/anfragen']));
  });
});
