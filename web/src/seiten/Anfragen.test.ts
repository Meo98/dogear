import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import Anfragen from './Anfragen.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import { anforderer } from '../suche/anforderer.svelte';
import type { Anfrage } from '../lib/api/modelle';

// Nur gegen den fetch-Mock: nie ein echtes POST an den Server (Nochmals würde Shelfmark laden lassen).

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const anfrage = (id: number, extra: Partial<Anfrage> = {}): Anfrage => ({
  id,
  quelleId: `hardcover:${id}`,
  titel: `Titel ${id}`,
  autoren: ['Franz Kafka'],
  art: 'BUCH',
  stand: 'WARTET',
  fortschritt: null,
  meldung: null,
  buchId: null,
  erstellt: id,
  nochmalsMoeglich: false,
  ...extra,
});

type Aufruf = { pfad: string; methode: string };
let aufrufe: Aufruf[];
let liste: () => Anfrage[];
let nochmalsAntwort: () => Response;
let sichtbar: DocumentVisibilityState;

const listenAbrufe = () => aufrufe.filter((a) => a.pfad === '/api/anfragen' && a.methode === 'GET').length;

function sichtbarkeit(s: DocumentVisibilityState) {
  sichtbar = s;
  document.dispatchEvent(new Event('visibilitychange'));
}

beforeEach(() => {
  anforderer.zuruecksetzen();
  aufrufe = [];
  sichtbar = 'visible';
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => sichtbar });
  liste = () => [anfrage(1)];
  nochmalsAntwort = () => json(200, anfrage(1));
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const a = { pfad, methode: init.method ?? 'GET' };
      aufrufe.push(a);
      if (pfad === '/api/anfragen' && a.methode === 'GET') return json(200, liste());
      if (/^\/api\/anfragen\/\d+\/nochmals$/.test(pfad) && a.methode === 'POST') return nochmalsAntwort();
      if (pfad.startsWith('/api/quelle/angebote?')) return json(200, []);
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  anforderer.zuruecksetzen();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  // Eigene Eigenschaft weg, damit wieder der jsdom-Getter gilt.
  delete (document as { visibilityState?: unknown }).visibilityState;
});

describe('Anfragen', () => {
  it('pollt10sNurSichtbar', async () => {
    vi.useFakeTimers();
    render(Anfragen);
    await vi.advanceTimersByTimeAsync(0);
    expect(listenAbrufe()).toBe(1);
    expect(screen.getByText('Titel 1')).toBeTruthy();

    await vi.advanceTimersByTimeAsync(9_999);
    expect(listenAbrufe()).toBe(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(listenAbrufe()).toBe(2);

    // Unsichtbar: kein Neuladen, auch nicht nach langer Zeit.
    sichtbarkeit('hidden');
    await vi.advanceTimersByTimeAsync(60_000);
    expect(listenAbrufe()).toBe(2);

    // Wieder sichtbar: sofort laden, dann wieder alle 10 s (nur eine Schleife).
    liste = () => [anfrage(1, { stand: 'LAEDT', fortschritt: 0.42 })];
    sichtbarkeit('visible');
    await vi.advanceTimersByTimeAsync(0);
    expect(listenAbrufe()).toBe(3);
    expect(screen.getByText('Lädt 42 %')).toBeTruthy();
    expect(screen.getByRole('progressbar').getAttribute('aria-valuenow')).toBe('42');
    await vi.advanceTimersByTimeAsync(10_000);
    expect(listenAbrufe()).toBe(4);
    await vi.advanceTimersByTimeAsync(10_000);
    expect(listenAbrufe()).toBe(5);
  });

  it('pollingEndetBeimVerlassen', async () => {
    vi.useFakeTimers();
    const { unmount } = render(Anfragen);
    await vi.advanceTimersByTimeAsync(0);
    expect(listenAbrufe()).toBe(1);
    unmount();
    await vi.advanceTimersByTimeAsync(60_000);
    // Auch ein Sichtbarkeitswechsel nach dem Verlassen startet nichts mehr.
    sichtbarkeit('hidden');
    sichtbarkeit('visible');
    await vi.advanceTimersByTimeAsync(30_000);
    expect(listenAbrufe()).toBe(1);
  });

  it('nochmalsNurWennMoeglich', async () => {
    liste = () => [
      anfrage(1, { stand: 'FEHLGESCHLAGEN', meldung: 'Download abgebrochen', nochmalsMoeglich: true }),
      anfrage(2, { stand: 'FEHLGESCHLAGEN', meldung: 'Nicht gefunden', nochmalsMoeglich: false }),
      anfrage(3, { stand: 'WARTET' }),
    ];
    render(Anfragen);
    render(Meldung);
    expect(await screen.findByText('Download abgebrochen')).toBeTruthy();
    const knoepfe = screen.getAllByRole('button', { name: 'Nochmals' });
    expect(knoepfe).toHaveLength(1);
    expect(knoepfe[0].closest('li')?.textContent).toContain('Titel 1');

    // Doppelklick: nur ein POST, danach still neu laden.
    const vorher = listenAbrufe();
    await fireEvent.click(knoepfe[0]);
    await fireEvent.click(knoepfe[0]);
    await vi.waitFor(() => expect(listenAbrufe()).toBe(vorher + 1));
    const posts = aufrufe.filter((a) => a.methode === 'POST');
    expect(posts).toEqual([{ pfad: '/api/anfragen/1/nochmals', methode: 'POST' }]);

    // Fehler des Servers erscheint als Meldung.
    nochmalsAntwort = () => json(409, { meldung: 'Läuft schon' });
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByText('Läuft schon')).toBeTruthy();
  });

  it('andereVersionNurBeiFehlschlag', async () => {
    liste = () => [
      anfrage(1, { stand: 'FEHLGESCHLAGEN', art: 'HOERBUCH', titel: 'Der Process', meldung: 'Falsches Buch' }),
      anfrage(2, { stand: 'FEHLGESCHLAGEN', quelleId: '' }),
      anfrage(3, { stand: 'FERTIG', meldung: 'Nicht automatisch zugeordnet' }),
      anfrage(4, { stand: 'IN_BIBLIOTHEK', buchId: 'li_4' }),
    ];
    render(Anfragen);
    expect(await screen.findByText('Der Process')).toBeTruthy();
    const knoepfe = screen.getAllByRole('button', { name: 'Andere Version' });
    expect(knoepfe).toHaveLength(1);
    expect(screen.getByText('Nicht automatisch zugeordnet')).toBeTruthy();
    // In der Bibliothek: Link zum Buch.
    expect(screen.getByRole('link', { name: 'In der Bibliothek' }).getAttribute('href')).toBe('/buch/li_4');

    await fireEvent.click(knoepfe[0]);
    expect(anforderer.blatt?.fund).toMatchObject({
      quelleId: 'hardcover:1',
      titel: 'Der Process',
      autoren: ['Franz Kafka'],
    });
    expect(anforderer.blatt?.art).toBe('HOERBUCH');
    await vi.waitFor(() => expect(aufrufe.some((a) => a.pfad.startsWith('/api/quelle/angebote?'))).toBe(true));
    // Das Blatt fragt nur Angebote ab, es fordert nichts an.
    expect(aufrufe.filter((a) => a.methode === 'POST')).toEqual([]);
  });

  it('leerText', async () => {
    liste = () => [];
    render(Anfragen);
    expect(
      await screen.findByText('Noch keine Anfragen. Such ein Buch und tippe auf «Buch anfordern».'),
    ).toBeTruthy();
  });
});
