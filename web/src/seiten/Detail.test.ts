import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/svelte';
import Detail from './Detail.svelte';
import AbgleichBlatt from '../verwaltung/AbgleichBlatt.svelte';
import { abgleich } from '../verwaltung/abgleich.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import { gehe, route } from '../lib/router';
import type { BuchDetail, BuchKurz, VerwaltungsRechte } from '../lib/api/modelle';
import { anforderer } from '../suche/anforderer.svelte';
import { rechteZuruecksetzen, verwaltung } from '../verwaltung/rechte.svelte';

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

const ALLE: VerwaltungsRechte = {
  admin: true,
  aendern: true,
  loeschen: true,
  hochladen: true,
  coverImBuchordner: false,
  absWebUrl: 'https://abs.test/audiobookshelf',
  faehigkeiten: [],
};
const LESER: VerwaltungsRechte = {
  admin: false,
  aendern: false,
  loeschen: false,
  hochladen: false,
  coverImBuchordner: false,
  absWebUrl: null,
  faehigkeiten: [],
};

type Aufruf = { pfad: string; methode: string; body?: BodyInit | null };

let buch: () => Response;
let antwortAuf: Record<string, () => Response>;
let aufrufe: Aufruf[];

beforeEach(() => {
  gehe({ seite: 'buch', id: 'li_1' }, undefined, true);
  aufrufe = [];
  buch = () => json(200, detail());
  antwortAuf = {};
  // Die bisherigen Tests laufen mit allen Rechten (Löschen nur noch bei `loeschen`).
  verwaltung.rechte = ALLE;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode, body: init.body });
      const eigene = antwortAuf[`${methode} ${pfad}`];
      if (eigene) return eigene();
      if (methode === 'GET' && pfad === '/api/buch/li_1') return buch();
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  abgleich.schliessen();
  vi.unstubAllGlobals();
  rechteZuruecksetzen();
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
    expect(JSON.parse(put.body as string)).toStrictEqual({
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
    expect(JSON.parse(ohneGet()[0].body as string)).toStrictEqual({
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

  it('menueNachRechten', async () => {
    const neu = ['Bearbeiten', 'Metadaten abgleichen', 'Cover ändern', 'In Audiobookshelf öffnen'];
    // Leser: weder die neuen Punkte noch «Aus Bibliothek löschen»; ohne Anfrage gar kein Menü.
    verwaltung.rechte = LESER;
    const { unmount } = render(Detail, { props: { id: 'li_1' } });
    await screen.findByRole('heading', { name: 'Der Process' });
    expect(screen.queryByRole('button', { name: 'Weitere Optionen' })).toBeNull();
    unmount();

    // Leser mit eigener Anfrage: nur «Falsches Buch».
    buch = () => json(200, detail({}, { ausAnfrage: true }));
    const zwei = render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.getAllByRole('menuitem').map((e) => e.textContent?.trim())).toEqual([
      'Falsches Buch … andere Version wählen',
    ]);
    zwei.unmount();

    // Admin: alles.
    verwaltung.rechte = ALLE;
    buch = () => json(200, detail());
    render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.getAllByRole('menuitem').map((e) => e.textContent?.trim())).toEqual([
      ...neu,
      'Aus Bibliothek löschen',
    ]);
  });

  it('menueEinzelneRechte', async () => {
    // Nur löschen: nur «Aus Bibliothek löschen».
    verwaltung.rechte = { ...LESER, loeschen: true };
    const { unmount } = render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.getAllByRole('menuitem').map((e) => e.textContent?.trim())).toEqual(['Aus Bibliothek löschen']);
    unmount();

    // Ändern ohne Hochladen: kein «Cover ändern»; ABS-Knopf nur mit Adresse.
    verwaltung.rechte = { ...LESER, aendern: true, absWebUrl: 'https://abs.test' };
    render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.getAllByRole('menuitem').map((e) => e.textContent?.trim())).toEqual([
      'Bearbeiten',
      'Metadaten abgleichen',
      'In Audiobookshelf öffnen',
    ]);
  });

  it('coverAendernVerstecktWennImBuchordner', async () => {
    verwaltung.rechte = { ...ALLE, coverImBuchordner: true };
    const { container } = render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    expect(screen.getByRole('menuitem', { name: 'Bearbeiten' })).toBeTruthy();
    expect(screen.queryByRole('menuitem', { name: 'Cover ändern' })).toBeNull();
    expect(container.querySelector('input[type="file"]')).toBeNull();
    // Der Ausweg bleibt: in ABS ändern.
    expect(screen.getByRole('menuitem', { name: 'In Audiobookshelf öffnen' })).toBeTruthy();
  });

  it('absLinkOeffnetNeuenTab', async () => {
    render(Detail, { props: { id: 'li_1' } });
    await fireEvent.click(await screen.findByRole('button', { name: 'Weitere Optionen' }));
    const link = screen.getByRole('menuitem', { name: 'In Audiobookshelf öffnen' });
    expect(link.tagName).toBe('A');
    expect(link.getAttribute('href')).toBe('https://abs.test/audiobookshelf/item/li_1');
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toBe('noopener noreferrer');
  });

  it('coverHochgeladenLaedtBildNeu', async () => {
    antwortAuf['PUT /api/verwaltung/buch/li_1/cover'] = () => new Response(null, { status: 204 });
    render(Meldung);
    const { container } = render(Detail, { props: { id: 'li_1' } });
    await screen.findByRole('heading', { name: 'Der Process' });
    const bild = () => container.querySelector('.cover img')!.getAttribute('src');
    expect(bild()).toBe('/api/buch/li_1/cover');

    const eingabe = container.querySelector<HTMLInputElement>('input[type="file"]')!;
    expect(eingabe.getAttribute('accept')).toBe('image/jpeg,image/png,image/webp');
    const klick = vi.spyOn(eingabe, 'click');
    await menue('Cover ändern');
    expect(klick).toHaveBeenCalledTimes(1);

    const datei = new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], 'cover.png', { type: 'image/png' });
    Object.defineProperty(eingabe, 'files', { value: [datei], configurable: true });
    await fireEvent.change(eingabe);
    await vi.waitFor(() => expect(ohneGet()).toHaveLength(1));
    const [put] = ohneGet();
    expect(put.pfad).toBe('/api/verwaltung/buch/li_1/cover');
    expect(put.methode).toBe('PUT');
    // Rohes Bild als Blob (der Browser setzt Content-Length selbst), kein Multipart.
    expect(put.body).toBe(datei);
    await vi.waitFor(() => expect(bild()).toMatch(/^\/api\/buch\/li_1\/cover\?v=\d+$/));
    expect(screen.getByText('Cover geändert')).toBeTruthy();
  });

  it('coverFalscherTypOhneUpload', async () => {
    render(Meldung);
    const { container } = render(Detail, { props: { id: 'li_1' } });
    await screen.findByRole('heading', { name: 'Der Process' });
    const eingabe = container.querySelector<HTMLInputElement>('input[type="file"]')!;
    const datei = new File([new Uint8Array(4)], 'IMG_1.heic', { type: 'image/heic' });
    Object.defineProperty(eingabe, 'files', { value: [datei], configurable: true });
    await fireEvent.change(eingabe);
    expect(await screen.findByText('Nur JPEG, PNG oder WebP')).toBeTruthy();
    expect(ohneGet()).toEqual([]);
  });

  it('coverFehlerDesServersKlar', async () => {
    const faelle: [number, () => Response, string][] = [
      [413, () => json(413, { meldung: 'Cover zu gross (höchstens 10 MB)' }), 'Cover zu gross (höchstens 10 MB)'],
      // Ein Proxy davor antwortet ohne JSON: trotzdem ein klarer Text.
      [413, () => new Response('<html>413</html>', { status: 413 }), 'Cover zu gross (höchstens 10 MB)'],
      [415, () => new Response('', { status: 415 }), 'Nur JPEG, PNG oder WebP'],
      [411, () => json(411, { meldung: 'Content-Length fehlt' }), 'Content-Length fehlt'],
      [
        409,
        () => json(409, { meldung: 'Cover liegen in ABS im Buchordner – bitte in Audiobookshelf ändern' }),
        'Cover liegen in ABS im Buchordner – bitte in Audiobookshelf ändern',
      ],
    ];
    render(Meldung);
    for (const [, antwort, text] of faelle) {
      verwaltung.rechte = ALLE;
      antwortAuf['PUT /api/verwaltung/buch/li_1/cover'] = antwort;
      const { container, unmount } = render(Detail, { props: { id: 'li_1' } });
      await screen.findByRole('heading', { name: 'Der Process' });
      const eingabe = container.querySelector<HTMLInputElement>('input[type="file"]')!;
      const datei = new File([new Uint8Array(4)], 'cover.jpg', { type: 'image/jpeg' });
      Object.defineProperty(eingabe, 'files', { value: [datei], configurable: true });
      await fireEvent.change(eingabe);
      expect(await screen.findByText(text)).toBeTruthy();
      expect(container.querySelector('.cover img')!.getAttribute('src')).toBe('/api/buch/li_1/cover');
      unmount();
    }
  });

  it('coverImBuchordner409LaedtRechteNeu', async () => {
    antwortAuf['PUT /api/verwaltung/buch/li_1/cover'] = () =>
      json(409, { meldung: 'Cover liegen in ABS im Buchordner – bitte in Audiobookshelf ändern' });
    antwortAuf['GET /api/verwaltung/rechte'] = () => json(200, { ...ALLE, coverImBuchordner: true });
    render(Meldung);
    const { container } = render(Detail, { props: { id: 'li_1' } });
    await screen.findByRole('heading', { name: 'Der Process' });
    const eingabe = container.querySelector<HTMLInputElement>('input[type="file"]')!;
    Object.defineProperty(eingabe, 'files', {
      value: [new File([new Uint8Array(4)], 'cover.jpg', { type: 'image/jpeg' })],
      configurable: true,
    });
    await fireEvent.change(eingabe);
    // Die Rechte kommen frisch: «Cover ändern» verschwindet.
    await vi.waitFor(() => expect(container.querySelector('input[type="file"]')).toBeNull());
  });

  it('bearbeitenSpeichernLaedtDetailNeu', async () => {
    const metadaten = {
      buchId: 'li_1',
      titel: 'Der Process',
      autoren: ['Franz Kafka'],
      reihe: 'Romane',
      reihenNummer: null,
      beschreibung: 'Ein Roman.',
      stand: 42,
    };
    antwortAuf['GET /api/verwaltung/buch/li_1/metadaten'] = () => json(200, metadaten);
    antwortAuf['PUT /api/verwaltung/buch/li_1/metadaten'] = () => json(200, { ...metadaten, titel: 'Der Proceß' });
    render(Detail, { props: { id: 'li_1' } });
    await menue('Bearbeiten');
    const titel = (await screen.findByDisplayValue('Der Process')) as HTMLInputElement;
    buch = () => json(200, detail({ titel: 'Der Proceß' }));
    await fireEvent.input(titel, { target: { value: 'Der Proceß' } });
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    expect(await screen.findByRole('heading', { name: 'Der Proceß' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Speichern' })).toBeNull();
    expect(aufrufe.filter((a) => a.methode === 'GET' && a.pfad === '/api/buch/li_1')).toHaveLength(2);
  });

  it('abgleichenOeffnetBlattUndLaedtNeu', async () => {
    const treffer = {
      trefferId: 't1',
      anbieter: 'openlibrary',
      titel: 'Der Proceß',
      untertitel: null,
      autoren: 'Franz Kafka',
      jahr: '1925',
      reihe: null,
      reihenNummer: null,
      beschreibung: null,
      hatCover: true,
    };
    const suche = new URLSearchParams({ anbieter: 'openlibrary', titel: 'Der Process', autor: 'Franz Kafka' });
    const stand = { buchId: 'li_1', titel: 'Der Process', autoren: [], reihe: null, reihenNummer: null, beschreibung: null };
    antwortAuf['GET /api/verwaltung/buch/li_1/metadaten'] = () => json(200, { ...stand, stand: 1700 });
    antwortAuf[`GET /api/verwaltung/buch/li_1/treffer?${suche}`] = () => json(200, [treffer]);
    antwortAuf['POST /api/verwaltung/buch/li_1/abgleich'] = () => json(200, { ...stand, stand: 1800 });
    render(Meldung);
    render(AbgleichBlatt);
    const { container } = render(Detail, { props: { id: 'li_1' } });
    await screen.findByRole('heading', { name: 'Der Process' });
    await menue('Metadaten abgleichen');
    const zeile = (await screen.findByText('Der Proceß')).closest('li') as HTMLElement;
    buch = () => json(200, detail({ titel: 'Der Proceß' }));
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Übernehmen' }));
    await vi.waitFor(() => expect(ohneGet()).toHaveLength(1));
    expect(JSON.parse(ohneGet()[0].body as string)).toEqual({
      trefferId: 't1',
      felder: ['TITEL', 'AUTOREN', 'REIHE', 'BESCHREIBUNG', 'COVER'],
      stand: 1700,
    });
    // Blatt zu, Detail neu geladen, Cover mit Cache-Buster.
    expect(await screen.findByRole('heading', { name: 'Der Proceß' })).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'Metadaten abgleichen' })).toBeNull();
    expect(screen.getByText('Metadaten übernommen')).toBeTruthy();
    expect(container.querySelector('.cover img')!.getAttribute('src')).toMatch(/^\/api\/buch\/li_1\/cover\?v=\d+$/);
  });

  it('abgleichenOhneStandBleibtZu', async () => {
    antwortAuf['GET /api/verwaltung/buch/li_1/metadaten'] = () => json(403, { meldung: 'Keine Berechtigung' });
    render(Meldung);
    render(AbgleichBlatt);
    render(Detail, { props: { id: 'li_1' } });
    await menue('Metadaten abgleichen');
    expect(await screen.findByText('Keine Berechtigung')).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'Metadaten abgleichen' })).toBeNull();
    expect(aufrufe.some((a) => a.pfad.includes('/treffer?'))).toBe(false);
  });
});
