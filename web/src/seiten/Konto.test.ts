import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/svelte';
import Konto from './Konto.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import KontoMenue from '../lib/ui/KontoMenue.svelte';
import { gehe, route } from '../lib/router';
import { sitzung } from '../lib/sitzung.svelte';
import { spieler } from '../hoeren/spieler.svelte';
import { rechteZuruecksetzen, verwaltung } from '../verwaltung/rechte.svelte';
import { FAEHIGKEIT, type Geraet, type VerwaltungsRechte } from '../lib/api/modelle';

// Nur gegen den fetch-Mock: nie ein echter Server, nie ein echtes Abmelden.

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}
const leer = () => new Response(null, { status: 204 });

const LESER: VerwaltungsRechte = {
  admin: false,
  aendern: false,
  loeschen: false,
  hochladen: false,
  coverImBuchordner: false,
  absWebUrl: null,
  faehigkeiten: [FAEHIGKEIT.KONTO],
};

const GERAETE: Geraet[] = [
  { id: '0123456789abcdef', name: 'Web – Testbrowser/1.0', erstellt: 1766000700000, zuletztGenutzt: 1766000800000, diesesGeraet: true },
  { id: 'fedcba9876543210', name: 'Liber-App/0.10', erstellt: 1766000600000, zuletztGenutzt: null, diesesGeraet: false },
];

type Aufruf = { pfad: string; methode: string; body?: string };
let aufrufe: Aufruf[];
let rechte: () => Response;
let antwortAuf: Record<string, () => Response>;

const von = (methode: string, pfad: string) => aufrufe.filter((a) => a.methode === methode && a.pfad === pfad);

beforeEach(() => {
  gehe({ seite: 'konto' }, undefined, true);
  sitzung.benutzer = 'leser1';
  aufrufe = [];
  rechte = () => json(200, LESER);
  antwortAuf = {};
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode, body: init.body as string | undefined });
      const eigene = antwortAuf[`${methode} ${pfad}`];
      if (eigene) return eigene();
      if (methode === 'GET' && pfad === '/api/verwaltung/rechte') return rechte();
      if (methode === 'GET' && pfad === '/api/konto/geraete') return json(200, GERAETE);
      return leer();
    }),
  );
});

afterEach(() => {
  cleanup();
  rechteZuruecksetzen();
  sitzung.benutzer = null;
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function zeigen() {
  render(Meldung);
  render(Konto);
}

const feld = (name: string) => screen.getByLabelText(name) as HTMLInputElement;

async function passwortEingeben(alt: string, neu: string, wiederholung: string) {
  await fireEvent.input(feld('Altes Passwort'), { target: { value: alt } });
  await fireEvent.input(feld('Neues Passwort'), { target: { value: neu } });
  await fireEvent.input(feld('Neues Passwort wiederholen'), { target: { value: wiederholung } });
  await fireEvent.click(screen.getByRole('button', { name: 'Passwort ändern' }));
}

describe('Konto', () => {
  it('passwortAendernSchicktAltUndNeu', async () => {
    zeigen();
    await screen.findByText('Liber-App/0.10');
    await passwortEingeben('geheim-leser1', 'neu-geheim-leser1', 'neu-geheim-leser1');
    await vi.waitFor(() => expect(von('PUT', '/api/konto/passwort')).toHaveLength(1));
    expect(JSON.parse(von('PUT', '/api/konto/passwort')[0].body!)).toEqual({
      alt: 'geheim-leser1',
      neu: 'neu-geheim-leser1',
    });
    expect(await screen.findByText('Passwort geändert')).toBeTruthy();
    expect(feld('Altes Passwort').value).toBe('');
    // Die Meldung des Servers erscheint wörtlich.
    antwortAuf['PUT /api/konto/passwort'] = () => json(403, { meldung: 'Altes Passwort falsch' });
    await passwortEingeben('falsch-leser1', 'neu-geheim-leser1', 'neu-geheim-leser1');
    expect(await screen.findByText('Altes Passwort falsch')).toBeTruthy();
    antwortAuf['PUT /api/konto/passwort'] = () => json(422, { meldung: 'Passwort zu kurz (mindestens 8 Zeichen)' });
    await passwortEingeben('geheim-leser1', 'kurz', 'kurz');
    expect(await screen.findByText('Passwort zu kurz (mindestens 8 Zeichen)')).toBeTruthy();
    // Ein Fehler beim Passwort meldet nicht ab.
    expect(route.ziel).toEqual({ seite: 'konto' });
  });

  it('wiederholungMussPassen', async () => {
    zeigen();
    await screen.findByText('Liber-App/0.10');
    await passwortEingeben('geheim-leser1', 'neu-geheim-leser1', 'neu-geheim-leserX');
    expect(await screen.findByText('Die Wiederholung passt nicht zum neuen Passwort')).toBeTruthy();
    expect(von('PUT', '/api/konto/passwort')).toHaveLength(0);
  });

  it('geraetAbmelden', async () => {
    zeigen();
    const app = (await screen.findByText('Liber-App/0.10')).closest('li') as HTMLElement;
    const dieses = screen.getByText('Web – Testbrowser/1.0').closest('li') as HTMLElement;
    // Das eigene Gerät ist markiert, das andere nicht.
    expect(within(dieses).getByText('Dieses Gerät')).toBeTruthy();
    expect(within(app).queryByText('Dieses Gerät')).toBeNull();
    await fireEvent.click(within(app).getByRole('button', { name: 'Abmelden' }));
    await vi.waitFor(() => expect(von('DELETE', '/api/konto/geraete/fedcba9876543210')).toHaveLength(1));
    await vi.waitFor(() => expect(screen.queryByText('Liber-App/0.10')).toBeNull());
    expect(screen.getByText('Web – Testbrowser/1.0')).toBeTruthy();
    expect(route.ziel).toEqual({ seite: 'konto' });
  });

  it('eigenesGeraetAbmeldenMeldetAb', async () => {
    vi.spyOn(spieler, 'beenden').mockResolvedValue();
    zeigen();
    const dieses = (await screen.findByText('Web – Testbrowser/1.0')).closest('li') as HTMLElement;
    await fireEvent.click(within(dieses).getByRole('button', { name: 'Abmelden' }));
    // Wie «Abmelden» im Menü: der Server widerruft über die Web-Sitzung.
    await vi.waitFor(() => expect(route.ziel).toEqual({ seite: 'anmelden' }));
    expect(von('POST', '/api/web/abmelden')).toHaveLength(1);
    expect(sitzung.benutzer).toBeNull();
  });

  it('ueberallAbmeldenFuehrtZurAnmeldung', async () => {
    vi.spyOn(spieler, 'beenden').mockResolvedValue();
    zeigen();
    await screen.findByText('Liber-App/0.10');
    await fireEvent.click(screen.getByRole('button', { name: 'Überall abmelden' }));
    // Erst nach Bestätigung.
    const dialog = await screen.findByRole('dialog', { name: 'Überall abmelden?' });
    expect(von('POST', '/api/konto/ueberall-abmelden')).toHaveLength(0);
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Abbrechen' }));
    expect(von('POST', '/api/konto/ueberall-abmelden')).toHaveLength(0);
    await fireEvent.click(screen.getByRole('button', { name: 'Überall abmelden' }));
    const nochmal = await screen.findByRole('dialog', { name: 'Überall abmelden?' });
    await fireEvent.click(within(nochmal).getByRole('button', { name: 'Überall abmelden' }));
    await vi.waitFor(() => expect(route.ziel).toEqual({ seite: 'anmelden' }));
    expect(von('POST', '/api/konto/ueberall-abmelden')).toHaveLength(1);
    expect(sitzung.benutzer).toBeNull();
    expect(verwaltung.rechte.faehigkeiten).toEqual([]);
  });

  it('ohneFaehigkeitNichtVerfuegbar', async () => {
    // ABS-Betrieb: kein `faehigkeiten`, also keine Konto-Seite und kein Aufruf, der 503 gäbe.
    rechte = () => json(200, { ...LESER, faehigkeiten: [] });
    zeigen();
    expect(await screen.findByText('Nicht verfügbar')).toBeTruthy();
    expect(screen.queryByLabelText('Altes Passwort')).toBeNull();
    expect(aufrufe.filter((a) => a.pfad.startsWith('/api/konto'))).toEqual([]);
  });

  it('kontoMenueNurMitFaehigkeit', async () => {
    render(KontoMenue);
    await fireEvent.click(screen.getByRole('button', { name: 'Konto' }));
    expect(screen.queryByRole('menuitem', { name: 'Konto' })).toBeNull();
    verwaltung.rechte = LESER;
    const link = await screen.findByRole('menuitem', { name: 'Konto' });
    expect(link.getAttribute('href')).toBe('/konto');
  });
});
