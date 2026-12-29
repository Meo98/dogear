import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/svelte';
import Konten from './Konten.svelte';
import Verwaltung from '../seiten/Verwaltung.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import { gehe } from '../lib/router';
import { sitzung } from '../lib/sitzung.svelte';
import { rechteZuruecksetzen, verwaltung } from './rechte.svelte';
import { FAEHIGKEIT, type KontoInfo, type VerwaltungsRechte } from '../lib/api/modelle';

// Nur gegen den fetch-Mock: nie ein echtes Konto anlegen, ändern oder löschen.

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const ADMIN: VerwaltungsRechte = {
  admin: true,
  aendern: true,
  loeschen: true,
  hochladen: true,
  coverImBuchordner: false,
  absWebUrl: null,
  faehigkeiten: [FAEHIGKEIT.KONTO, FAEHIGKEIT.KONTEN],
};

function konto(id: string, name: string, rest: Partial<KontoInfo> = {}): KontoInfo {
  return {
    id,
    name,
    admin: false,
    aendern: false,
    loeschen: false,
    hochladen: false,
    aktiv: true,
    erstellt: 1766000700000,
    zuletztGesehen: null,
    ...rest,
  };
}

type Aufruf = { pfad: string; methode: string; body?: string };
let aufrufe: Aufruf[];
let rechte: () => Response;
let liste: KontoInfo[];
let antwortAuf: Record<string, () => Response>;

const von = (methode: string, pfad: string) => aufrufe.filter((a) => a.methode === methode && a.pfad === pfad);

beforeEach(() => {
  gehe({ seite: 'verwaltung' }, undefined, true);
  sitzung.benutzer = null;
  aufrufe = [];
  rechte = () => json(200, ADMIN);
  liste = [konto('k1', 'admin1', { admin: true, aendern: true, loeschen: true, hochladen: true }), konto('k2', 'leser1')];
  antwortAuf = {};
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode, body: init.body as string | undefined });
      const eigene = antwortAuf[`${methode} ${pfad}`];
      if (eigene) return eigene();
      if (methode === 'GET' && pfad === '/api/verwaltung/rechte') return rechte();
      if (methode === 'GET' && pfad === '/api/verwaltung/uebersicht')
        return json(200, { fehlend: [], doppelt: [], dateinamenTitel: [] });
      if (methode === 'GET' && pfad === '/api/verwaltung/ignoriert') return json(200, []);
      if (methode === 'GET' && pfad === '/api/verwaltung/konten') return json(200, liste);
      return new Response(null, { status: 204 });
    }),
  );
});

afterEach(() => {
  cleanup();
  sitzung.benutzer = null;
  rechteZuruecksetzen();
  vi.unstubAllGlobals();
});

function zeigen() {
  verwaltung.rechte = ADMIN;
  render(Meldung);
  render(Konten);
}

const zeileVon = async (name: string) => (await screen.findByText(name)).closest('li') as HTMLElement;
const haekchen = (wurzel: HTMLElement, name: string) => within(wurzel).getByRole('checkbox', { name }) as HTMLInputElement;

describe('Konten', () => {
  it('nurFuerAdminMitFaehigkeit', async () => {
    // Admin unter eigenen Konten: Abschnitt «Konten» mit der Liste.
    render(Verwaltung);
    expect(await screen.findByRole('heading', { name: 'Konten' })).toBeTruthy();
    expect(await screen.findByText('leser1')).toBeTruthy();
    cleanup();
    // Admin ohne Fähigkeit (ABS-Betrieb): kein Abschnitt, kein Aufruf.
    aufrufe = [];
    rechte = () => json(200, { ...ADMIN, faehigkeiten: [] });
    render(Verwaltung);
    expect(await screen.findByRole('heading', { name: 'Bibliothek scannen' })).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'Konten' })).toBeNull();
    cleanup();
    // Fähigkeit, aber kein Admin: ebenfalls nicht.
    rechte = () => json(200, { ...ADMIN, admin: false, faehigkeiten: [FAEHIGKEIT.KONTEN] });
    render(Verwaltung);
    expect(await screen.findByRole('heading', { name: 'Doppelte Einträge' })).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'Konten' })).toBeNull();
    expect(von('GET', '/api/verwaltung/konten')).toHaveLength(0);
  });

  it('anlegenZeigtNeuesKonto', async () => {
    antwortAuf['POST /api/verwaltung/konten'] = () => json(201, konto('k3', 'leser2', { hochladen: true }));
    zeigen();
    await screen.findByText('leser1');
    const form = screen.getByRole('form', { name: 'Konto anlegen' });
    await fireEvent.input(within(form).getByLabelText('Name'), { target: { value: ' leser2 ' } });
    await fireEvent.input(within(form).getByLabelText('Passwort'), { target: { value: 'geheim-leser2' } });
    await fireEvent.click(haekchen(form, 'Hochladen'));
    await fireEvent.click(within(form).getByRole('button', { name: 'Anlegen' }));
    expect(await screen.findByText('leser2')).toBeTruthy();
    expect(JSON.parse(von('POST', '/api/verwaltung/konten')[0].body!)).toEqual({
      name: 'leser2',
      passwort: 'geheim-leser2',
      admin: false,
      aendern: false,
      loeschen: false,
      hochladen: true,
    });
    // Formular wieder leer.
    expect((within(form).getByLabelText('Passwort') as HTMLInputElement).value).toBe('');
    // 409 «Name schon vergeben» als Meldung, nichts angehängt.
    antwortAuf['POST /api/verwaltung/konten'] = () => json(409, { meldung: 'Name schon vergeben' });
    await fireEvent.input(within(form).getByLabelText('Name'), { target: { value: 'leser1' } });
    await fireEvent.input(within(form).getByLabelText('Passwort'), { target: { value: 'geheim-leser1' } });
    await fireEvent.click(within(form).getByRole('button', { name: 'Anlegen' }));
    expect(await screen.findByText('Name schon vergeben')).toBeTruthy();
    expect(screen.getAllByText('leser1')).toHaveLength(1);
  });

  it('rechteUndAktivUmschalten', async () => {
    antwortAuf['PUT /api/verwaltung/konten/k2'] = () => json(200, konto('k2', 'leser1', { aendern: true }));
    zeigen();
    const zeile = await zeileVon('leser1');
    await fireEvent.click(haekchen(zeile, 'Ändern'));
    await vi.waitFor(() => expect(von('PUT', '/api/verwaltung/konten/k2')).toHaveLength(1));
    expect(JSON.parse(von('PUT', '/api/verwaltung/konten/k2')[0].body!)).toEqual({
      admin: false,
      aendern: true,
      loeschen: false,
      hochladen: false,
      aktiv: true,
    });
    await vi.waitFor(() => expect(haekchen(zeile, 'Ändern').checked).toBe(true));
    antwortAuf['PUT /api/verwaltung/konten/k2'] = () => json(200, konto('k2', 'leser1', { aendern: true, aktiv: false }));
    await fireEvent.click(haekchen(zeile, 'Aktiv'));
    await vi.waitFor(() => expect(von('PUT', '/api/verwaltung/konten/k2')).toHaveLength(2));
    expect(JSON.parse(von('PUT', '/api/verwaltung/konten/k2')[1].body!).aktiv).toBe(false);
    await vi.waitFor(() => expect(within(zeile).getByText('Gesperrt')).toBeTruthy());
  });

  it('letzterAdminMeldung', async () => {
    antwortAuf['PUT /api/verwaltung/konten/k1'] = () => json(409, { meldung: 'Das letzte aktive Admin-Konto muss bleiben' });
    zeigen();
    const zeile = await zeileVon('admin1');
    await fireEvent.click(haekchen(zeile, 'Admin'));
    expect(await screen.findByText('Das letzte aktive Admin-Konto muss bleiben')).toBeTruthy();
    // Der Schalter springt auf den Stand des Servers zurück.
    await vi.waitFor(() => expect(haekchen(zeile, 'Admin').checked).toBe(true));
    // Ebenso beim Löschen.
    antwortAuf['DELETE /api/verwaltung/konten/k1'] = () => json(409, { meldung: 'Das letzte aktive Admin-Konto muss bleiben' });
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Konto löschen' }));
    const dialog = await screen.findByRole('dialog', { name: 'Konto löschen?' });
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Löschen' }));
    await vi.waitFor(() => expect(von('DELETE', '/api/verwaltung/konten/k1')).toHaveLength(1));
    expect(await screen.findAllByText('Das letzte aktive Admin-Konto muss bleiben')).toBeTruthy();
    expect(screen.getByText('admin1')).toBeTruthy();
  });

  it('loeschenFragtNach', async () => {
    zeigen();
    const zeile = await zeileVon('leser1');
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Konto löschen' }));
    const dialog = await screen.findByRole('dialog', { name: 'Konto löschen?' });
    expect(within(dialog).getByText('«leser1»')).toBeTruthy();
    expect(von('DELETE', '/api/verwaltung/konten/k2')).toHaveLength(0);
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Abbrechen' }));
    expect(von('DELETE', '/api/verwaltung/konten/k2')).toHaveLength(0);
    expect(screen.getByText('leser1')).toBeTruthy();
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Konto löschen' }));
    const nochmal = await screen.findByRole('dialog', { name: 'Konto löschen?' });
    await fireEvent.click(within(nochmal).getByRole('button', { name: 'Löschen' }));
    await vi.waitFor(() => expect(von('DELETE', '/api/verwaltung/konten/k2')).toHaveLength(1));
    await vi.waitFor(() => expect(screen.queryByText('leser1')).toBeNull());
  });

  it('passwortSetzen', async () => {
    zeigen();
    const zeile = await zeileVon('leser1');
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Passwort setzen' }));
    const dialog = await screen.findByRole('dialog', { name: 'Passwort setzen' });
    await fireEvent.input(within(dialog).getByLabelText('Neues Passwort'), { target: { value: 'neu-geheim-leser1' } });
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Setzen' }));
    await vi.waitFor(() => expect(von('PUT', '/api/verwaltung/konten/k2/passwort')).toHaveLength(1));
    expect(JSON.parse(von('PUT', '/api/verwaltung/konten/k2/passwort')[0].body!)).toEqual({ neu: 'neu-geheim-leser1' });
    expect(await screen.findByText('Passwort gesetzt')).toBeTruthy();
  });

  it('eigenesKontoMarkiert', async () => {
    sitzung.benutzer = 'admin1';
    zeigen();
    const eigenes = await zeileVon('admin1');
    const fremdes = await zeileVon('leser1');
    expect(within(eigenes).getByText('Du')).toBeTruthy();
    expect(within(fremdes).queryByText('Du')).toBeNull();
    // Sich selbst sperren oder löschen geht hier nicht; bei anderen schon.
    expect(within(eigenes).queryByRole('button', { name: 'Konto löschen' })).toBeNull();
    expect(within(eigenes).queryByRole('checkbox', { name: 'Aktiv' })).toBeNull();
    expect(within(fremdes).getByRole('button', { name: 'Konto löschen' })).toBeTruthy();
    expect(within(fremdes).getByRole('checkbox', { name: 'Aktiv' })).toBeTruthy();
  });

  it('eigeneAdminRechteNurMitRueckfrage', async () => {
    sitzung.benutzer = 'admin1';
    antwortAuf['PUT /api/verwaltung/konten/k1'] = () => json(409, { meldung: 'Das letzte aktive Admin-Konto muss bleiben' });
    zeigen();
    const eigenes = await zeileVon('admin1');
    await fireEvent.click(haekchen(eigenes, 'Admin'));
    const dialog = await screen.findByRole('dialog', { name: 'Eigene Admin-Rechte abgeben?' });
    expect(von('PUT', '/api/verwaltung/konten/k1')).toHaveLength(0);
    expect(haekchen(eigenes, 'Admin').checked).toBe(true);
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Abbrechen' }));
    expect(von('PUT', '/api/verwaltung/konten/k1')).toHaveLength(0);
    await fireEvent.click(haekchen(eigenes, 'Admin'));
    const nochmal = await screen.findByRole('dialog', { name: 'Eigene Admin-Rechte abgeben?' });
    await fireEvent.click(within(nochmal).getByRole('button', { name: 'Abgeben' }));
    await vi.waitFor(() => expect(von('PUT', '/api/verwaltung/konten/k1')).toHaveLength(1));
    expect(JSON.parse(von('PUT', '/api/verwaltung/konten/k1')[0].body!).admin).toBe(false);
    // Der Server schützt den letzten Admin weiterhin: 409 als Meldung, Schalter bleibt.
    expect(await screen.findByText('Das letzte aktive Admin-Konto muss bleiben')).toBeTruthy();
    expect(haekchen(eigenes, 'Admin').checked).toBe(true);
    // Andere Rechte des eigenen Kontos ohne Rückfrage.
    antwortAuf['PUT /api/verwaltung/konten/k1'] = () => json(200, liste[0]);
    await fireEvent.click(haekchen(eigenes, 'Hochladen'));
    await vi.waitFor(() => expect(von('PUT', '/api/verwaltung/konten/k1')).toHaveLength(2));
    expect(screen.queryByRole('dialog', { name: 'Eigene Admin-Rechte abgeben?' })).toBeNull();
  });
});
