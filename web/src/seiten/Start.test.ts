import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/svelte';
import Start from './Start.svelte';
import { route } from '../lib/router';
import type { BuchKurz, Fund, Vorschlaege } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const BUCH: BuchKurz = {
  id: 'li_1',
  titel: 'Der Process',
  autor: 'Franz Kafka',
  reihe: null,
  format: 'HOERBUCH',
  hinzugefuegt: 0,
  fortschritt: 0.2,
  dauerSekunden: 10000,
};

const FUND: Fund = {
  quelleId: 'ol:1',
  titel: 'Das Schloss',
  autoren: ['Franz Kafka', 'Max Brod'],
  coverUrl: '/api/quelle/cover?u=1',
  jahr: 1926,
  beschreibung: null,
  reihe: null,
  reihenNummer: null,
};

const VORSCHLAEGE: Vorschlaege = {
  reihen: [{ titel: 'Für dich', genre: null, funde: [FUND] }],
  erstellt: 1,
  hinweis: null,
};

const BERECHNET: Vorschlaege = { reihen: [], erstellt: 0, hinweis: 'Vorschläge werden berechnet' };

let weiter: () => Response;
let vorschlaege: () => Response;
let aufrufe: string[];

beforeEach(() => {
  history.replaceState(null, '', '/');
  aufrufe = [];
  weiter = () => json(200, [BUCH]);
  vorschlaege = () => json(200, VORSCHLAEGE);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string) => {
      aufrufe.push(pfad);
      if (pfad === '/api/weiter') return weiter();
      if (pfad === '/api/vorschlaege') return vorschlaege();
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('Start', () => {
  it('weiterUndVorschlaegeGezeigt', async () => {
    render(Start);
    const weiterReihe = await screen.findByRole('region', { name: 'Weiterlesen & Weiterhören' });
    const kachel = within(weiterReihe).getByRole('link', { name: /Der Process/ });
    expect(kachel.getAttribute('href')).toBe('/buch/li_1');
    expect(within(weiterReihe).getByText('2:13 h übrig')).toBeTruthy();
    const fuerDich = await screen.findByRole('region', { name: 'Für dich' });
    expect(within(fuerDich).getByText('Das Schloss')).toBeTruthy();
    expect(within(fuerDich).getByText('Franz Kafka')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Genres anpassen' })).toBeTruthy();
    // Beide parallel geladen.
    expect(aufrufe).toEqual(expect.arrayContaining(['/api/weiter', '/api/vorschlaege']));
  });

  it('vorschlagFehlerVersteecktNurReihen', async () => {
    vorschlaege = () => json(500, { meldung: 'Quellen kaputt' });
    render(Start);
    expect(await screen.findByRole('region', { name: 'Weiterlesen & Weiterhören' })).toBeTruthy();
    await vi.waitFor(() => expect(aufrufe).toContain('/api/vorschlaege'));
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.queryByText('Quellen kaputt')).toBeNull();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.queryByRole('region', { name: 'Für dich' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Nochmals' })).toBeNull();
  });

  it('leerZeigtNochNichtsAngefangen', async () => {
    weiter = () => json(200, []);
    render(Start);
    expect(await screen.findByText('Noch nichts angefangen.')).toBeTruthy();
    expect(screen.getByText('Weiterlesen & Weiterhören')).toBeTruthy();
  });

  it('weiterFehlerZeigtNochmals', async () => {
    weiter = () => json(503, null);
    render(Start);
    expect(await screen.findByText('Server nicht erreichbar')).toBeTruthy();
    weiter = () => json(200, [BUCH]);
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByRole('region', { name: 'Weiterlesen & Weiterhören' })).toBeTruthy();
  });

  it('hinweisMitGenreKnopf', async () => {
    vorschlaege = () => json(200, { reihen: [], erstellt: 1, hinweis: 'Wähle Genres für bessere Vorschläge.' });
    render(Start);
    expect(await screen.findByText('Wähle Genres für bessere Vorschläge.')).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'Genres wählen' }));
    expect(route.ziel).toEqual({ seite: 'genres' });
    expect(location.pathname).toBe('/genres');
  });

  it('hinweisKeineNeuenHeisstGenresAnpassen', async () => {
    vorschlaege = () =>
      json(200, { reihen: [], erstellt: 1, hinweis: 'Zu deinen Genres gibt es gerade keine neuen Vorschläge' });
    render(Start);
    const text = await screen.findByText('Zu deinen Genres gibt es gerade keine neuen Vorschläge');
    // Genres sind schon gewählt: der Knopf in der Hinweiskarte lädt zum Anpassen ein, nicht zum Wählen.
    const karte = text.closest('.hinweis') as HTMLElement;
    expect(within(karte).getByRole('button', { name: 'Genres anpassen' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Genres wählen' })).toBeNull();
    // Nur ein «Genres anpassen» auf der Seite, nicht noch einmal darunter.
    expect(screen.getAllByRole('button', { name: 'Genres anpassen' })).toHaveLength(1);
    await fireEvent.click(within(karte).getByRole('button', { name: 'Genres anpassen' }));
    expect(route.ziel).toEqual({ seite: 'genres' });
  });

  it('fundKlickOeffnetFundDetail', async () => {
    render(Start);
    const fuerDich = await screen.findByRole('region', { name: 'Für dich' });
    await fireEvent.click(within(fuerDich).getByRole('button', { name: /Das Schloss/ }));
    expect(route.ziel).toEqual({ seite: 'fund' });
    expect(route.zustand).toEqual(FUND);
    // Der Fund liegt im Umschlag des Routers in history.state (übersteht Neuladen).
    expect((history.state as { daten: unknown }).daten).toEqual(FUND);
  });

  it('berechnungFragtNachUndGibtMitNochmalsAuf', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    vorschlaege = () => json(200, BERECHNET);
    render(Start);
    expect(await screen.findByText('Vorschläge werden berechnet …')).toBeTruthy();
    const anzahl = () => aufrufe.filter((p) => p === '/api/vorschlaege').length;
    expect(anzahl()).toBe(1);
    // Alle 5 s nachfragen, höchstens fünfmal.
    for (let i = 2; i <= 6; i++) {
      await vi.advanceTimersByTimeAsync(5000);
      expect(anzahl()).toBe(i);
    }
    expect(await screen.findByText('Vorschläge sind noch nicht da.')).toBeTruthy();
    expect(screen.queryByText('Vorschläge werden berechnet …')).toBeNull();
    await vi.advanceTimersByTimeAsync(20000);
    expect(anzahl()).toBe(6);
    // «Nochmals» fragt sofort; jetzt sind die Vorschläge da.
    vorschlaege = () => json(200, VORSCHLAEGE);
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByRole('region', { name: 'Für dich' })).toBeTruthy();
    expect(anzahl()).toBe(7);
    expect(screen.queryByText('Vorschläge sind noch nicht da.')).toBeNull();
  });

  it('berechnungEndetSobaldVorschlaegeDa', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    vorschlaege = () => json(200, BERECHNET);
    render(Start);
    expect(await screen.findByText('Vorschläge werden berechnet …')).toBeTruthy();
    vorschlaege = () => json(200, VORSCHLAEGE);
    await vi.advanceTimersByTimeAsync(5000);
    expect(await screen.findByRole('region', { name: 'Für dich' })).toBeTruthy();
    await vi.advanceTimersByTimeAsync(30000);
    expect(aufrufe.filter((p) => p === '/api/vorschlaege').length).toBe(2);
  });
});
