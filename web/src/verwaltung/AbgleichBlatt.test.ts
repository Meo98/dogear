import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/svelte';
import AbgleichBlatt from './AbgleichBlatt.svelte';
import { abgleich } from './abgleich.svelte';
import { rechteZuruecksetzen, verwaltung } from './rechte.svelte';
import { FAEHIGKEIT, type BuchKurz, type Treffer, type VerwaltungsRechte } from '../lib/api/modelle';

// Nur gegen den fetch-Mock: nie ein echter Abgleich, nie ein Bild vom Anbieter.

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const ALLE: VerwaltungsRechte = {
  admin: true,
  aendern: true,
  loeschen: true,
  hochladen: true,
  coverImBuchordner: false,
  absWebUrl: null,
  faehigkeiten: [],
};

const buch: BuchKurz = {
  id: 'li_1',
  titel: 'Kafka Der Process',
  autor: 'Franz Kafka',
  reihe: null,
  format: 'EPUB',
  hinzugefuegt: 1,
  fortschritt: null,
  dauerSekunden: null,
};

function treffer(rest: Partial<Treffer> = {}): Treffer {
  return {
    trefferId: 't1',
    anbieter: 'google',
    titel: 'Der Process',
    untertitel: 'Roman',
    autoren: 'Franz Kafka, Max Brod',
    jahr: '1925',
    reihe: 'Romane',
    reihenNummer: '2',
    beschreibung: '<p>Ein <b>Roman</b>.</p>',
    hatCover: true,
    ...rest,
  };
}

type Aufruf = { pfad: string; methode: string; body?: string };
let aufrufe: Aufruf[];
let suche: () => Response;
let uebernehmen: () => Response;
let metadaten: () => Response;

beforeEach(() => {
  abgleich.schliessen();
  verwaltung.rechte = ALLE;
  aufrufe = [];
  suche = () => json(200, [treffer()]);
  uebernehmen = () => json(200, {});
  metadaten = () => json(200, { buchId: 'li_1', titel: 'x', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 1900 });
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode, body: init.body as string | undefined });
      if (methode === 'GET' && pfad.startsWith('/api/verwaltung/buch/li_1/treffer?')) return suche();
      if (methode === 'POST' && pfad === '/api/verwaltung/buch/li_1/abgleich') return uebernehmen();
      if (methode === 'GET' && pfad === '/api/verwaltung/buch/li_1/metadaten') return metadaten();
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  abgleich.schliessen();
  rechteZuruecksetzen();
  vi.unstubAllGlobals();
});

async function zeigen(): Promise<HTMLElement> {
  render(AbgleichBlatt);
  abgleich.oeffnen(buch, 1700);
  const titel = await screen.findByText('Der Process');
  return titel.closest('li') as HTMLElement;
}

const haekchen = (zeile: HTMLElement, name: string) => within(zeile).queryByRole('checkbox', { name }) as HTMLInputElement | null;
const suchfeld = (name: string) => within(screen.getByRole('search')).getByLabelText(name) as HTMLInputElement;
const posts = () => aufrufe.filter((a) => a.methode === 'POST');

describe('AbgleichBlatt', () => {
  it('zeigtSuchfelderUndTreffer', async () => {
    const zeile = await zeigen();
    expect(suchfeld('Titel').value).toBe('Kafka Der Process');
    expect(suchfeld('Autor').value).toBe('Franz Kafka');
    // Open Library zuerst, wie die Vorgabe für Bücher und Comics.
    const chips = within(screen.getByRole('group', { name: 'Anbieter' })).getAllByRole('button');
    expect(chips.map((c) => c.textContent?.trim())).toEqual(['Open Library', 'Google Books', 'Audible.de', 'iTunes']);
    expect(screen.getByRole('button', { name: 'Open Library' }).getAttribute('aria-pressed')).toBe('true');
    expect(within(zeile).getByText('Roman')).toBeTruthy();
    expect(within(zeile).getByText('Franz Kafka, Max Brod')).toBeTruthy();
    expect(within(zeile).getByText('1925')).toBeTruthy();
    expect(within(zeile).getByText('Romane 2')).toBeTruthy();
    // Vorschau nur über die Server-Route, nie eine Anbieter-URL.
    const bild = zeile.querySelector('img') as HTMLImageElement;
    expect(bild.getAttribute('src')).toBe('/api/verwaltung/treffer/t1/cover');
  });

  it('beschreibungOhneHtml', async () => {
    // Maskiertes HTML erscheint wörtlich als Text.
    suche = () => json(200, [treffer({ beschreibung: '&lt;img src=x onerror=…&gt;' })]);
    let zeile = await zeigen();
    expect(within(zeile).getByText('<img src=x onerror=…>')).toBeTruthy();
    expect(zeile.querySelectorAll('img')).toHaveLength(1);
    cleanup();
    abgleich.schliessen();
    // Echtes HTML wird nie eingesetzt: nur sein Text, kein zweites Bild.
    suche = () => json(200, [treffer({ beschreibung: '<img src=x onerror="alert(1)"><p>Text</p>' })]);
    zeile = await zeigen();
    expect(within(zeile).getByText('Text')).toBeTruthy();
    expect(zeile.querySelectorAll('img')).toHaveLength(1);
  });

  it('coverHaekchenNurMitRecht', async () => {
    let zeile = await zeigen();
    for (const name of ['Titel', 'Autor', 'Reihe', 'Beschreibung', 'Cover']) {
      expect(haekchen(zeile, name)?.checked).toBe(true);
    }
    cleanup();
    abgleich.schliessen();
    // Cover im Buchordner: kein Häkchen «Cover».
    verwaltung.rechte = { ...ALLE, coverImBuchordner: true };
    zeile = await zeigen();
    expect(haekchen(zeile, 'Titel')?.checked).toBe(true);
    expect(haekchen(zeile, 'Cover')).toBeNull();
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Übernehmen' }));
    expect(JSON.parse(posts()[0].body!).felder).toEqual(['TITEL', 'AUTOREN', 'REIHE', 'BESCHREIBUNG']);
    cleanup();
    abgleich.schliessen();
    // Ohne Hochladen ebenso nicht.
    verwaltung.rechte = { ...ALLE, hochladen: false };
    zeile = await zeigen();
    expect(haekchen(zeile, 'Cover')).toBeNull();
    cleanup();
    abgleich.schliessen();
    // Treffer ohne Cover: Häkchen aus und gesperrt.
    verwaltung.rechte = ALLE;
    suche = () => json(200, [treffer({ hatCover: false })]);
    zeile = await zeigen();
    expect(haekchen(zeile, 'Cover')?.checked).toBe(false);
    expect(haekchen(zeile, 'Cover')?.disabled).toBe(true);
  });

  it('itunesOhneCoverHaekchen', async () => {
    // Eigene Anbieter: iTunes-Cover dürfen nicht übernommen werden, nur angesehen.
    verwaltung.rechte = { ...ALLE, faehigkeiten: [FAEHIGKEIT.EIGENE_ANBIETER] };
    suche = () => json(200, [treffer({ anbieter: 'itunes' })]);
    const zeile = await zeigen();
    expect(haekchen(zeile, 'Titel')?.checked).toBe(true);
    expect(haekchen(zeile, 'Cover')).toBeNull();
    expect(within(zeile).getByText('iTunes-Cover nur als Vorschau')).toBeTruthy();
    // Die Vorschau bleibt.
    expect(zeile.querySelector('img')?.getAttribute('src')).toBe('/api/verwaltung/treffer/t1/cover');
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Übernehmen' }));
    expect(JSON.parse(posts()[0].body!).felder).toEqual(['TITEL', 'AUTOREN', 'REIHE', 'BESCHREIBUNG']);
    cleanup();
    abgleich.schliessen();
    // Unter ABS (ohne Fähigkeit) übernimmt ABS das iTunes-Cover wie bisher.
    verwaltung.rechte = ALLE;
    const abs = await zeigen();
    expect(haekchen(abs, 'Cover')?.checked).toBe(true);
    expect(within(abs).queryByText('iTunes-Cover nur als Vorschau')).toBeNull();
  });

  it('openLibraryMitCoverHaekchen', async () => {
    verwaltung.rechte = { ...ALLE, faehigkeiten: [FAEHIGKEIT.EIGENE_ANBIETER] };
    suche = () => json(200, [treffer({ anbieter: 'openlibrary' })]);
    const zeile = await zeigen();
    expect(haekchen(zeile, 'Cover')?.checked).toBe(true);
    expect(within(zeile).queryByText('iTunes-Cover nur als Vorschau')).toBeNull();
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Übernehmen' }));
    expect(JSON.parse(posts()[0].body!).felder).toEqual(['TITEL', 'AUTOREN', 'REIHE', 'BESCHREIBUNG', 'COVER']);
  });

  it('ohneHaekchenGesperrt', async () => {
    const zeile = await zeigen();
    const knopf = within(zeile).getByRole('button', { name: 'Übernehmen' }) as HTMLButtonElement;
    expect(knopf.disabled).toBe(false);
    for (const name of ['Titel', 'Autor', 'Reihe', 'Beschreibung', 'Cover']) {
      await fireEvent.click(haekchen(zeile, name)!);
    }
    expect(knopf.disabled).toBe(true);
    await fireEvent.click(knopf);
    expect(posts()).toEqual([]);
    // Ein Häkchen reicht wieder.
    await fireEvent.click(haekchen(zeile, 'Reihe')!);
    expect(knopf.disabled).toBe(false);
    await fireEvent.click(knopf);
    expect(JSON.parse(posts()[0].body!)).toEqual({ trefferId: 't1', felder: ['REIHE'], stand: 1700 });
  });

  it('keineTreffer', async () => {
    suche = () => json(200, []);
    render(AbgleichBlatt);
    abgleich.oeffnen(buch, 1700);
    expect(await screen.findByText('Keine Treffer')).toBeTruthy();
  });

  it('keineTrefferGoogleZeigtHinweis', async () => {
    suche = () => json(200, []);
    render(AbgleichBlatt);
    abgleich.oeffnen(buch, 1700);
    await screen.findByText('Keine Treffer');
    await fireEvent.click(screen.getByRole('button', { name: 'Google Books' }));
    expect(
      await screen.findByText('Keine Treffer. Google Books begrenzt Anfragen ohne API-Schlüssel – anderen Anbieter versuchen.'),
    ).toBeTruthy();
  });

  it('keineTrefferAndererAnbieterNormalerText', async () => {
    suche = () => json(200, []);
    render(AbgleichBlatt);
    abgleich.oeffnen(buch, 1700);
    expect(await screen.findByText('Keine Treffer')).toBeTruthy();
    expect(screen.queryByText(/begrenzt Anfragen/)).toBeNull();
  });

  it('vorschauFehlerZeigtText', async () => {
    suche = () => json(200, [treffer(), treffer({ trefferId: 't2', titel: 'Das Schloss', hatCover: false })]);
    const zeile = await zeigen();
    expect(within(zeile).queryByText('Keine Vorschau')).toBeNull();
    await fireEvent.error(zeile.querySelector('img')!);
    expect(within(zeile).getByText('Keine Vorschau')).toBeTruthy();
    expect(zeile.querySelector('img')).toBeNull();
    // Ohne Cover gar kein Bildabruf.
    const zweite = screen.getByText('Das Schloss').closest('li') as HTMLElement;
    expect(zweite.querySelector('img')).toBeNull();
    expect(within(zweite).getByText('Keine Vorschau')).toBeTruthy();
  });

  it('suchenMitEigenemText', async () => {
    await zeigen();
    await fireEvent.input(suchfeld('Titel'), { target: { value: 'Der Proceß' } });
    await fireEvent.input(suchfeld('Autor'), { target: { value: '' } });
    await fireEvent.click(screen.getByRole('button', { name: 'Suchen' }));
    const gets = aufrufe.filter((a) => a.methode === 'GET');
    expect(gets).toHaveLength(2);
    const p = new URL(gets[1].pfad, 'http://x').searchParams;
    expect(p.get('titel')).toBe('Der Proceß');
    expect(p.get('autor')).toBe('');
  });

  it('serverFehlerBeimUebernehmen', async () => {
    for (const [status, text] of [
      [422, 'Ungültig: titel'],
      [502, 'Cover konnte nicht geladen werden'],
      [409, 'Inzwischen geändert – bitte neu laden'],
    ] as const) {
      uebernehmen = () => json(status, { meldung: text });
      const zeile = await zeigen();
      await fireEvent.click(within(zeile).getByRole('button', { name: 'Übernehmen' }));
      expect((await screen.findByRole('alert')).textContent).toContain(text);
      // Blatt bleibt offen.
      expect(screen.getByRole('heading', { name: 'Metadaten abgleichen' })).toBeTruthy();
      cleanup();
      abgleich.schliessen();
    }
  });

  it('konfliktNeuLadenUndErneutUebernehmen', async () => {
    uebernehmen = () => json(409, { meldung: 'Inzwischen geändert – bitte neu laden' });
    const zeile = await zeigen();
    expect(screen.queryByRole('button', { name: 'Neu laden' })).toBeNull();
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Übernehmen' }));
    expect((await screen.findByRole('alert')).textContent).toContain('Inzwischen geändert – bitte neu laden');
    uebernehmen = () => json(200, {});
    await fireEvent.click(screen.getByRole('button', { name: 'Neu laden' }));
    await vi.waitFor(() => expect(screen.queryByRole('button', { name: 'Neu laden' })).toBeNull());
    expect(screen.queryByRole('alert')).toBeNull();
    // Treffer stehen noch: erneut übernehmen, jetzt mit dem frischen Stand.
    await fireEvent.click(within(screen.getByText('Der Process').closest('li') as HTMLElement).getByRole('button', { name: 'Übernehmen' }));
    await vi.waitFor(() => expect(posts()).toHaveLength(2));
    expect(JSON.parse(posts()[1].body!).stand).toBe(1900);
  });

  it('abgelaufenZeigtMeldungUndSuchtNeu', async () => {
    uebernehmen = () => json(404, { meldung: 'Treffer abgelaufen – bitte neu suchen' });
    const zeile = await zeigen();
    suche = () => json(200, [treffer({ trefferId: 't7', titel: 'Der Process (neu)' })]);
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Übernehmen' }));
    expect((await screen.findByRole('alert')).textContent).toContain('Treffer abgelaufen – bitte neu suchen');
    expect(await screen.findByText('Der Process (neu)')).toBeTruthy();
    expect(aufrufe.filter((a) => a.methode === 'GET')).toHaveLength(2);
  });
});
