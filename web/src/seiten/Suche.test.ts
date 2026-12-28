import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import Suche from './Suche.svelte';
import { gehe, route } from '../lib/router';
import { neuSuchen } from '../suche/suchlauf.svelte';
import { anforderer } from '../suche/anforderer.svelte';
import type { Fund, Suchergebnis } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const fund: Fund = {
  quelleId: 'hardcover:7',
  titel: 'Das Schloss',
  autoren: ['Franz Kafka'],
  coverUrl: null,
  jahr: 1926,
  beschreibung: null,
  reihe: null,
  reihenNummer: null,
};

const ergebnis = (e: Partial<Suchergebnis> = {}): Suchergebnis => ({
  bibliothek: [
    {
      id: 'li_1',
      titel: 'Der Process',
      autor: 'Franz Kafka',
      reihe: null,
      format: 'EPUB',
      hinzugefuegt: 1,
      fortschritt: null,
      dauerSekunden: null,
    },
  ],
  quellen: [fund],
  quellenHinweis: null,
  ...e,
});

let suche: (init: RequestInit) => Response | Promise<Response>;
let aufrufe: { pfad: string; methode: string }[];

beforeEach(() => {
  anforderer.zuruecksetzen();
  aufrufe = [];
  suche = () => json(200, ergebnis());
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      aufrufe.push({ pfad, methode: init.method ?? 'GET' });
      if (pfad.startsWith('/api/suche?')) return suche(init);
      // Nur Mock-Antworten; nie ein echter Server.
      return json(200, []);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('Suche', () => {
  it('zeigtBeideAbschnitte', async () => {
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    render(Suche);
    expect(await screen.findByRole('heading', { name: 'In deiner Bibliothek' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Aus deinen Quellen' })).toBeTruthy();
    expect(screen.getByRole('link', { name: /Der Process/ }).getAttribute('href')).toBe('/buch/li_1');
    expect(screen.getByText('Das Schloss', { selector: '.titel' })).toBeTruthy();
    expect(screen.getByText('Franz Kafka · 1926')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Buch anfordern' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Hörbuch anfordern' })).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'Andere Version' }));
    expect(anforderer.blatt?.fund).toEqual(fund);
    expect(anforderer.blatt?.art).toBe('BUCH');
    // Klick auf den Fund öffnet die Fund-Seite mit dem Fund im Zustand.
    await fireEvent.click(screen.getByRole('button', { name: /Das Schloss/ }));
    expect(route.ziel).toEqual({ seite: 'fund' });
    expect(route.zustand).toEqual(fund);
  });

  it('quellenHinweisStattFehler', async () => {
    suche = () => json(200, ergebnis({ bibliothek: [], quellen: [], quellenHinweis: 'Quellen gerade nicht erreichbar' }));
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    render(Suche);
    expect(await screen.findByText('Quellen gerade nicht erreichbar')).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'In deiner Bibliothek' })).toBeNull();
    expect(screen.queryByText('Keine Treffer in den Quellen.')).toBeNull();
    expect(screen.queryByText('Nochmals')).toBeNull();
  });

  it('keineTrefferInDenQuellen', async () => {
    suche = () => json(200, ergebnis({ quellen: [] }));
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    render(Suche);
    expect(await screen.findByText('Keine Treffer in den Quellen.')).toBeTruthy();
  });

  it('qAusUrl', async () => {
    gehe({ seite: 'suche', q: 'Der Proceß' }, undefined, true);
    render(Suche);
    await screen.findByRole('heading', { name: 'Aus deinen Quellen' });
    expect(aufrufe.filter((a) => a.pfad.startsWith('/api/suche'))).toEqual([
      { pfad: '/api/suche?q=Der%20Proce%C3%9F', methode: 'GET' },
    ]);
  });

  it('keinEigenesSuchfeld', async () => {
    // C12: gesucht wird nur im Feld der oberen Leiste (Rahmen); die Seite zeigt die Ergebnisse.
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    render(Suche);
    await screen.findByRole('heading', { name: 'Aus deinen Quellen' });
    expect(screen.queryByRole('searchbox')).toBeNull();
  });

  it('neuSuchenBeiGleichemText', async () => {
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    render(Suche);
    await screen.findByRole('heading', { name: 'Aus deinen Quellen' });
    neuSuchen();
    await vi.waitFor(() => expect(aufrufe.filter((a) => a.pfad === '/api/suche?q=Kafka')).toHaveLength(2));
  });

  it('alteSucheWirdAbgebrochen', async () => {
    const signale: AbortSignal[] = [];
    // Antwortet nie; endet erst mit dem Abbruch (wie fetch).
    suche = (init) =>
      new Promise<Response>((_, nein) => {
        signale.push(init.signal!);
        init.signal!.addEventListener('abort', () => nein(new DOMException('abgebrochen', 'AbortError')));
      });
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    const { unmount } = render(Suche);
    await vi.waitFor(() => expect(signale).toHaveLength(1));
    gehe({ seite: 'suche', q: 'Kafkas' }, undefined, true);
    await vi.waitFor(() => expect(signale).toHaveLength(2));
    expect(signale[0].aborted).toBe(true);
    expect(signale[1].aborted).toBe(false);
    // Abgebrochen zeigt keinen Fehler.
    expect(screen.queryByRole('button', { name: 'Nochmals' })).toBeNull();
    unmount();
    expect(signale[1].aborted).toBe(true);
  });

  it('fehlerZeigtNochmals', async () => {
    suche = () => json(500, { meldung: 'Suche fehlgeschlagen', buchId: null });
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    render(Suche);
    expect(await screen.findByText('Suche fehlgeschlagen')).toBeTruthy();
    suche = () => json(200, ergebnis());
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByRole('heading', { name: 'Aus deinen Quellen' })).toBeTruthy();
  });
});
