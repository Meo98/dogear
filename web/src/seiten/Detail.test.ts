import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import Detail from './Detail.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import { gehe, route } from '../lib/router';
import type { BuchDetail, BuchKurz } from '../lib/api/modelle';
import { anforderer } from '../suche/anforderer.svelte';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function detail(kurz: Partial<BuchKurz> = {}, rest: Partial<BuchDetail> = {}): BuchDetail {
  return {
    kurz: {
      id: 'li_1',
      titel: 'Der Process',
      autor: 'Franz Kafka',
      reihe: 'Romane',
      format: 'EPUB',
      hinzugefuegt: 1,
      fortschritt: null,
      dauerSekunden: null,
      ...kurz,
    },
    beschreibung: '<p>Ein Roman.</p>',
    seiten: 240,
    dauerSekunden: null,
    dateiGroesse: 1000,
    ausAnfrage: false,
    ...rest,
  };
}

type Aufruf = { pfad: string; methode: string; body?: string };

let buch: () => Response;
let antwortAuf: Record<string, () => Response>;
let aufrufe: Aufruf[];

beforeEach(() => {
  gehe({ seite: 'buch', id: 'li_1' }, undefined, true);
  aufrufe = [];
  buch = () => json(200, detail());
  antwortAuf = {};
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode, body: init.body as string | undefined });
      const eigene = antwortAuf[`${methode} ${pfad}`];
      if (eigene) return eigene();
      if (methode === 'GET' && pfad === '/api/buch/li_1') return buch();
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const ohneGet = () => aufrufe.filter((a) => a.methode !== 'GET');

async function menue(eintrag: string) {
  await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
  await fireEvent.click(screen.getByRole('menuitem', { name: eintrag }));
}

describe('Detail', () => {
  it('zeigtTitelAutorReiheUmfang', async () => {
    buch = () => json(200, detail({ fortschritt: 0.379 }));
    render(Detail, { props: { id: 'li_1' } });
    expect(await screen.findByRole('heading', { name: 'Der Process' })).toBeTruthy();
    expect(screen.getByText('Franz Kafka')).toBeTruthy();
    expect(screen.getByText('Romane')).toBeTruthy();
    expect(screen.getByText('240 Seiten · 37 % gelesen')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Weiterlesen' }).getAttribute('href')).toBe('/lesen/li_1');
  });

  it('hoerbuchZeigtAnhoeren', async () => {
    buch = () => json(200, detail({ format: 'HOERBUCH', dauerSekunden: 12300 }, { seiten: null, dauerSekunden: 12300 }));
    render(Detail, { props: { id: 'li_1' } });
    const knopf = await screen.findByRole('link', { name: 'Anhören' });
    expect(knopf.getAttribute('href')).toBe('/hoeren/li_1');
    expect(screen.queryByRole('link', { name: /Lesen/ })).toBeNull();
    expect(screen.getByText('3 h 25 min')).toBeTruthy();
    // Noch nicht angefangen: kein «Von vorn».
    expect(screen.queryByRole('button', { name: 'Von vorn beginnen' })).toBeNull();
  });

  it('lesbareFormateZeigenLesen', async () => {
    for (const format of ['EPUB', 'PDF', 'CBR', 'CBZ'] as const) {
      buch = () => json(200, detail({ format }));
      const { unmount } = render(Detail, { props: { id: 'li_1' } });
      expect((await screen.findByRole('link', { name: 'Lesen' })).getAttribute('href')).toBe('/lesen/li_1');
      unmount();
    }
  });

  it('mobiNichtUnterstuetzt', async () => {
    buch = () => json(200, detail({ format: 'ANDERES', fortschritt: 0.5 }));
    render(Detail, { props: { id: 'li_1' } });
    expect(await screen.findByText('Format wird noch nicht unterstützt')).toBeTruthy();
    expect(screen.queryByRole('link', { name: /Lesen|Anhören|Weiter/ })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Von vorn beginnen' })).toBeNull();
  });

  it('vonVornSendetVonVorn', async () => {
    buch = () => json(200, detail({ fortschritt: 0.5 }));
    antwortAuf['PUT /api/buch/li_1/fortschritt'] = () => new Response(null, { status: 204 });
    render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Von vorn beginnen' }));
    await vi.waitFor(() => expect(ohneGet()).toHaveLength(1));
    const [put] = ohneGet();
    expect(put.methode).toBe('PUT');
    expect(put.pfad).toBe('/api/buch/li_1/fortschritt');
    expect(JSON.parse(put.body!)).toStrictEqual({
      anteil: 0,
      locator: null,
      fertig: null,
      sekunden: null,
      dauer: null,
      vonVorn: true,
    });
    // Danach still neu geladen.
    await vi.waitFor(() => expect(aufrufe.filter((a) => a.pfad === '/api/buch/li_1')).toHaveLength(2));
  });

  it('vonVornHoerbuchSekundenNull', async () => {
    buch = () =>
      json(200, detail({ format: 'HOERBUCH', fortschritt: 0.5, dauerSekunden: 600 }, { seiten: null, dauerSekunden: 600 }));
    antwortAuf['PUT /api/buch/li_1/fortschritt'] = () => new Response(null, { status: 204 });
    render(Detail, { props: { id: 'li_1' } });
    expect(await screen.findByRole('link', { name: 'Weiterhören' })).toBeTruthy();
    expect(screen.getByText('5 min übrig')).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'Von vorn beginnen' }));
    await vi.waitFor(() => expect(ohneGet()).toHaveLength(1));
    expect(JSON.parse(ohneGet()[0].body!)).toStrictEqual({
      anteil: 0,
      locator: null,
      fertig: null,
      sekunden: 0,
      dauer: 600,
      vonVorn: true,
    });
  });

  it('vonVornFehlerZeigtMeldung', async () => {
    buch = () => json(200, detail({ fortschritt: 0.5 }));
    antwortAuf['PUT /api/buch/li_1/fortschritt'] = () => json(500, { meldung: 'ABS kaputt' });
    render(Meldung);
    render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Von vorn beginnen' }));
    expect(await screen.findByText('Zurücksetzen fehlgeschlagen: ABS kaputt')).toBeTruthy();
  });

  it('loeschenNurNachBestaetigung', async () => {
    antwortAuf['DELETE /api/buch/li_1'] = () => new Response(null, { status: 204 });
    render(Detail, { props: { id: 'li_1' } });
    await menue('Aus Bibliothek löschen');
    expect(screen.getByRole('heading', { name: 'Buch und Dateien endgültig löschen?' })).toBeTruthy();
    // Abbrechen: kein DELETE.
    await fireEvent.click(screen.getByRole('button', { name: 'Abbrechen' }));
    expect(screen.queryByRole('heading', { name: 'Buch und Dateien endgültig löschen?' })).toBeNull();
    expect(ohneGet()).toEqual([]);

    await menue('Aus Bibliothek löschen');
    await fireEvent.click(screen.getByRole('button', { name: 'Endgültig löschen' }));
    await vi.waitFor(() => expect(ohneGet()).toEqual([{ pfad: '/api/buch/li_1', methode: 'DELETE', body: undefined }]));
    await vi.waitFor(() => expect(route.ziel).toEqual({ seite: 'bibliothek' }));
    expect(location.pathname).toBe('/bibliothek');
  });

  it('loeschen403ZeigtServerMeldung', async () => {
    antwortAuf['DELETE /api/buch/li_1'] = () => json(403, { meldung: 'Dir fehlt das Recht zum Löschen' });
    render(Meldung);
    render(Detail, { props: { id: 'li_1' } });
    await menue('Aus Bibliothek löschen');
    await fireEvent.click(screen.getByRole('button', { name: 'Endgültig löschen' }));
    expect(await screen.findByText('Dir fehlt das Recht zum Löschen')).toBeTruthy();
    expect(route.ziel).toEqual({ seite: 'buch', id: 'li_1' });
  });

  it('falschNurBeiAusAnfrage', async () => {
    const { unmount } = render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.getByRole('menuitem', { name: 'Aus Bibliothek löschen' })).toBeTruthy();
    expect(screen.queryByRole('menuitem', { name: /Falsches Buch/ })).toBeNull();
    unmount();

    buch = () => json(200, detail({}, { ausAnfrage: true }));
    render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.getByRole('menuitem', { name: 'Falsches Buch … andere Version wählen' })).toBeTruthy();
  });

  it('falschOeffnetAngebote', async () => {
    buch = () => json(200, detail({}, { ausAnfrage: true }));
    antwortAuf['POST /api/buch/li_1/falsch'] = () =>
      json(200, { quelleId: 'hardcover:7', art: 'BUCH', titel: 'Der Proceß', autoren: ['Franz Kafka'] });
    const oeffneAngebote = vi.fn();
    render(Detail, { props: { id: 'li_1', oeffneAngebote } });
    await menue('Falsches Buch … andere Version wählen');
    expect(screen.getByRole('heading', { name: 'Falsches Buch?' })).toBeTruthy();
    expect(ohneGet()).toEqual([]);
    await fireEvent.click(screen.getByRole('button', { name: 'Löschen und andere wählen' }));
    await vi.waitFor(() => expect(oeffneAngebote).toHaveBeenCalledTimes(1));
    expect(ohneGet()).toEqual([{ pfad: '/api/buch/li_1/falsch', methode: 'POST', body: undefined }]);
    expect(oeffneAngebote).toHaveBeenCalledWith(
      {
        quelleId: 'hardcover:7',
        titel: 'Der Proceß',
        autoren: ['Franz Kafka'],
        coverUrl: null,
        jahr: null,
        beschreibung: null,
        reihe: null,
        reihenNummer: null,
      },
      'BUCH',
    );
    expect(route.ziel).toEqual({ seite: 'bibliothek' });
  });

  it('falschAngeboteFehlerIstKeinLoeschfehler', async () => {
    buch = () => json(200, detail({}, { ausAnfrage: true }));
    antwortAuf['POST /api/buch/li_1/falsch'] = () =>
      json(200, { quelleId: 'hardcover:7', art: 'BUCH', titel: 'Der Proceß', autoren: ['Franz Kafka'] });
    const oeffneAngebote = vi.fn(() => {
      throw new Error('Blatt kaputt');
    });
    render(Meldung);
    render(Detail, { props: { id: 'li_1', oeffneAngebote } });
    await menue('Falsches Buch … andere Version wählen');
    await fireEvent.click(screen.getByRole('button', { name: 'Löschen und andere wählen' }));
    await vi.waitFor(() => expect(oeffneAngebote).toHaveBeenCalledTimes(1));
    expect(route.ziel).toEqual({ seite: 'bibliothek' });
    expect(screen.queryByText('Löschen fehlgeschlagen')).toBeNull();
    expect(screen.getByText('Blatt kaputt')).toBeTruthy();
  });

  it('falschOeffnetStandardmaessigDasBlatt', async () => {
    anforderer.zuruecksetzen();
    buch = () => json(200, detail({}, { ausAnfrage: true }));
    antwortAuf['POST /api/buch/li_1/falsch'] = () =>
      json(200, { quelleId: 'hardcover:7', art: 'HOERBUCH', titel: 'Der Proceß', autoren: ['Franz Kafka'] });
    render(Detail, { props: { id: 'li_1' } });
    await menue('Falsches Buch … andere Version wählen');
    await fireEvent.click(screen.getByRole('button', { name: 'Löschen und andere wählen' }));
    await vi.waitFor(() => expect(anforderer.blatt?.fund.quelleId).toBe('hardcover:7'));
    expect(anforderer.blatt?.art).toBe('HOERBUCH');
    expect(aufrufe.some((a) => a.pfad === '/api/quelle/angebote?quelleId=hardcover%3A7&art=HOERBUCH')).toBe(true);
    anforderer.blattSchliessen();
  });

  it('falschOhneTitelNimmtBuchTitel', async () => {
    buch = () => json(200, detail({}, { ausAnfrage: true }));
    antwortAuf['POST /api/buch/li_1/falsch'] = () =>
      json(200, { quelleId: 'hardcover:7', art: 'HOERBUCH', titel: '', autoren: [] });
    const oeffneAngebote = vi.fn();
    render(Detail, { props: { id: 'li_1', oeffneAngebote } });
    await menue('Falsches Buch … andere Version wählen');
    await fireEvent.click(screen.getByRole('button', { name: 'Löschen und andere wählen' }));
    await vi.waitFor(() => expect(oeffneAngebote).toHaveBeenCalledTimes(1));
    const [fund, art] = oeffneAngebote.mock.calls[0];
    expect(fund).toMatchObject({ quelleId: 'hardcover:7', titel: 'Der Process', autoren: ['Franz Kafka'] });
    expect(art).toBe('HOERBUCH');
  });

  it('keinHerunterladen', async () => {
    buch = () => json(200, detail({ fortschritt: 0.5 }));
    render(Detail, { props: { id: 'li_1' } });
    await screen.findByRole('heading', { name: 'Der Process' });
    expect(screen.queryByText(/Herunterladen/)).toBeNull();
    await fireEvent.click(screen.getByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.queryByText(/Herunterladen/)).toBeNull();
  });

  it('beschreibungOhneHtml', async () => {
    buch = () => json(200, detail({}, { beschreibung: '<p>Vorher <img src=x onerror="alert(1)"> nachher</p>' }));
    const { container } = render(Detail, { props: { id: 'li_1' } });
    expect(await screen.findByText('Vorher nachher', { normalizer: (s) => s.replace(/\s+/g, ' ').trim() })).toBeTruthy();
    // Nur das Cover-Bild, kein eingeschleustes img.
    const bilder = [...container.querySelectorAll('img')];
    expect(bilder.every((b) => b.getAttribute('src') === '/api/buch/li_1/cover')).toBe(true);
    expect(container.innerHTML).not.toContain('onerror');
    const mehr = screen.getByRole('button', { name: 'Mehr' });
    await fireEvent.click(mehr);
    expect(screen.getByRole('button', { name: 'Weniger' })).toBeTruthy();
  });

  it('ladeFehlerZeigtNochmals', async () => {
    buch = () => json(404, { meldung: 'Buch nicht gefunden' });
    render(Detail, { props: { id: 'li_1' } });
    expect(await screen.findByText('Buch nicht gefunden')).toBeTruthy();
    buch = () => json(200, detail());
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByRole('heading', { name: 'Der Process' })).toBeTruthy();
  });
});
