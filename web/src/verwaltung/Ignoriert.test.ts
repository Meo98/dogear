import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/svelte';
import Verwaltung from '../seiten/Verwaltung.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import { gehe } from '../lib/router';
import { rechteZuruecksetzen } from './rechte.svelte';
import { FAEHIGKEIT, type IgnoriertInfo, type VerwaltungsRechte } from '../lib/api/modelle';

// Nur gegen den fetch-Mock: nie ein echtes Zurücknehmen, nie ein echter Scan.

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const KEINE: VerwaltungsRechte = {
  admin: false,
  aendern: false,
  loeschen: false,
  hochladen: false,
  coverImBuchordner: false,
  absWebUrl: null,
  faehigkeiten: [FAEHIGKEIT.IGNORIERLISTE],
};

const LISTE: IgnoriertInfo[] = [
  { id: 3, pfad: 'Kafka/Die Verwandlung', art: 'buecher', titel: 'Die Verwandlung', grund: 'doppelt', seit: 1766000900000 },
  { id: 4, pfad: 'Kafka/Das Schloss.epub', art: 'buecher', titel: null, grund: 'fehlt', seit: 1766000900000 },
];

type Aufruf = { pfad: string; methode: string };
let aufrufe: Aufruf[];
let rechte: () => Response;

const von = (methode: string, pfad: string) => aufrufe.filter((a) => a.methode === methode && a.pfad === pfad);

beforeEach(() => {
  gehe({ seite: 'verwaltung' }, undefined, true);
  aufrufe = [];
  rechte = () => json(200, { ...KEINE, loeschen: true });
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode });
      if (methode === 'GET' && pfad === '/api/verwaltung/rechte') return rechte();
      if (methode === 'GET' && pfad === '/api/verwaltung/uebersicht')
        return json(200, { fehlend: [], doppelt: [], dateinamenTitel: [] });
      if (methode === 'GET' && pfad === '/api/verwaltung/ignoriert') return json(200, LISTE);
      return new Response(null, { status: 204 });
    }),
  );
});

afterEach(() => {
  cleanup();
  rechteZuruecksetzen();
  vi.unstubAllGlobals();
});

describe('Ignoriert', () => {
  it('listeUndZuruecknehmen', async () => {
    render(Meldung);
    render(Verwaltung);
    expect(await screen.findByRole('heading', { name: 'Ignoriert' })).toBeTruthy();
    const erste = (await screen.findByText('Die Verwandlung')).closest('li') as HTMLElement;
    expect(within(erste).getByText('Kafka/Die Verwandlung')).toBeTruthy();
    // Ohne Titel steht der Pfad als Name da.
    const zweite = screen.getByText('Kafka/Das Schloss.epub').closest('li') as HTMLElement;
    await fireEvent.click(within(erste).getByRole('button', { name: 'Zurücknehmen' }));
    await vi.waitFor(() => expect(von('DELETE', '/api/verwaltung/ignoriert/3')).toHaveLength(1));
    await vi.waitFor(() => expect(screen.queryByText('Die Verwandlung')).toBeNull());
    expect(zweite.isConnected).toBe(true);
    expect(await screen.findByText('Zurückgenommen – das Buch erscheint nach dem Scan wieder')).toBeTruthy();
    cleanup();
    // Ohne Fähigkeit (ABS-Betrieb) oder ohne Recht: kein Abschnitt, kein Aufruf.
    for (const r of [{ ...KEINE, loeschen: true, faehigkeiten: [] }, { ...KEINE, aendern: true }]) {
      aufrufe = [];
      rechte = () => json(200, r);
      render(Verwaltung);
      await screen.findByRole('heading', { name: r.loeschen ? 'Doppelte Einträge' : 'Titel aus Dateinamen' });
      expect(screen.queryByRole('heading', { name: 'Ignoriert' })).toBeNull();
      expect(von('GET', '/api/verwaltung/ignoriert')).toHaveLength(0);
      cleanup();
    }
  });

  it('nachEntfernenNeuGeladen', async () => {
    rechte = () => json(200, { ...KEINE, loeschen: true });
    const fehlt = {
      buch: { id: 'li_f', titel: 'Das Schloss', autor: null, reihe: null, format: 'EPUB', hinzugefuegt: 1, fortschritt: null, dauerSekunden: null },
      pfad: 'Kafka/Das Schloss.epub',
      fehlt: true,
      ungueltig: false,
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (pfad: string, init: RequestInit = {}) => {
        const methode = init.method ?? 'GET';
        aufrufe.push({ pfad, methode });
        if (pfad === '/api/verwaltung/rechte') return rechte();
        if (pfad === '/api/verwaltung/uebersicht') return json(200, { fehlend: [fehlt], doppelt: [], dateinamenTitel: [] });
        if (pfad === '/api/verwaltung/ignoriert') return json(200, []);
        return new Response(null, { status: 204 });
      }),
    );
    render(Verwaltung);
    const zeile = (await screen.findByText('Kafka/Das Schloss.epub')).closest('li') as HTMLElement;
    await screen.findByText('Keine ignorierten Einträge');
    expect(von('GET', '/api/verwaltung/ignoriert')).toHaveLength(1);
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Eintrag entfernen' }));
    const dialog = await screen.findByRole('dialog', { name: 'Eintrag entfernen?' });
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Eintrag entfernen' }));
    await vi.waitFor(() => expect(von('GET', '/api/verwaltung/ignoriert')).toHaveLength(2));
  });
});
