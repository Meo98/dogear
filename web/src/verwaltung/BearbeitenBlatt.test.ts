import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import BearbeitenBlatt from './BearbeitenBlatt.svelte';
import type { MetadatenStand } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const PFAD = '/api/verwaltung/buch/li_1/metadaten';

function stand(rest: Partial<MetadatenStand> = {}): MetadatenStand {
  return {
    buchId: 'li_1',
    titel: 'Kafka_Der_Process',
    autoren: ['Franz Kafka', 'Max Brod'],
    reihe: 'Romane',
    reihenNummer: '2',
    beschreibung: 'Zeile eins\nZeile zwei',
    stand: 1700,
    ...rest,
  };
}

type Aufruf = { pfad: string; methode: string; body?: string };

let lesen: () => Response;
let speichern: () => Response;
let aufrufe: Aufruf[];

beforeEach(() => {
  aufrufe = [];
  lesen = () => json(200, stand());
  speichern = () => json(200, stand({ stand: 1800 }));
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode, body: init.body as string | undefined });
      if (pfad === PFAD && methode === 'GET') return lesen();
      if (pfad === PFAD && methode === 'PUT') return speichern();
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const puts = () => aufrufe.filter((a) => a.methode === 'PUT');
const feld = (name: string) => screen.getByLabelText(name) as HTMLInputElement | HTMLTextAreaElement;

function oeffnen() {
  const schliessen = vi.fn();
  const gespeichert = vi.fn();
  render(BearbeitenBlatt, { props: { buchId: 'li_1', offen: true, schliessen, gespeichert } });
  return { schliessen, gespeichert };
}

describe('BearbeitenBlatt', () => {
  it('zeigtRohtitel', async () => {
    oeffnen();
    expect(await screen.findByDisplayValue('Kafka_Der_Process')).toBeTruthy();
    expect(feld('Titel').value).toBe('Kafka_Der_Process');
    expect(feld('Autor').value).toBe('Franz Kafka, Max Brod');
    expect(feld('Reihe').value).toBe('Romane');
    expect(feld('Nr.').value).toBe('2');
    expect(feld('Beschreibung').value).toBe('Zeile eins\nZeile zwei');
    expect(screen.getByText('Mehrere mit Komma trennen, höchstens 10 Autoren')).toBeTruthy();
  });

  it('feldlaengenWieServer', async () => {
    oeffnen();
    await screen.findByDisplayValue('Kafka_Der_Process');
    // Grenzen aus Regeln.kt: Titel 300, Reihe 200, Nr. 20, Beschreibung 20000; Autor: 10 × 200 samt «, ».
    expect(feld('Titel').maxLength).toBe(300);
    expect(feld('Reihe').maxLength).toBe(200);
    expect(feld('Nr.').maxLength).toBe(20);
    expect(feld('Beschreibung').maxLength).toBe(20000);
    expect(feld('Autor').maxLength).toBe(10 * 200 + 9 * 2);
  });

  it('autorenAnKommaGetrennt', async () => {
    oeffnen();
    await screen.findByDisplayValue('Kafka_Der_Process');
    await fireEvent.input(feld('Autor'), { target: { value: ' Franz Kafka ,, Max Brod , ' } });
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    await vi.waitFor(() => expect(puts()).toHaveLength(1));
    expect(JSON.parse(puts()[0].body!).autoren).toStrictEqual(['Franz Kafka', 'Max Brod']);
  });

  it('speichernMitStand', async () => {
    const { schliessen, gespeichert } = oeffnen();
    await screen.findByDisplayValue('Kafka_Der_Process');
    await fireEvent.input(feld('Titel'), { target: { value: '  Der Process ' } });
    await fireEvent.input(feld('Reihe'), { target: { value: '' } });
    await fireEvent.input(feld('Nr.'), { target: { value: '' } });
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    await vi.waitFor(() => expect(gespeichert).toHaveBeenCalledTimes(1));
    expect(schliessen).toHaveBeenCalledTimes(1);
    expect(puts()).toHaveLength(1);
    expect(JSON.parse(puts()[0].body!)).toStrictEqual({
      titel: 'Der Process',
      autoren: ['Franz Kafka', 'Max Brod'],
      reihe: null,
      reihenNummer: null,
      beschreibung: 'Zeile eins\nZeile zwei',
      stand: 1700,
    });
  });

  it('konfliktBehaeltEingaben', async () => {
    speichern = () => json(409, { meldung: 'Inzwischen geändert – bitte neu laden' });
    const { schliessen, gespeichert } = oeffnen();
    await screen.findByDisplayValue('Kafka_Der_Process');
    await fireEvent.input(feld('Titel'), { target: { value: 'Mein Titel' } });
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    expect(await screen.findByText('Inzwischen geändert – bitte neu laden')).toBeTruthy();
    // Formular bleibt gefüllt und offen.
    expect(feld('Titel').value).toBe('Mein Titel');
    expect(schliessen).not.toHaveBeenCalled();
    expect(gespeichert).not.toHaveBeenCalled();

    // «Neu laden» holt den neuen Stand; danach geht er mit.
    lesen = () => json(200, stand({ titel: 'Der Process (neu)', stand: 1900 }));
    speichern = () => json(200, stand({ stand: 2000 }));
    await fireEvent.click(screen.getByRole('button', { name: 'Neu laden' }));
    expect(await screen.findByDisplayValue('Der Process (neu)')).toBeTruthy();
    expect(screen.queryByText('Inzwischen geändert – bitte neu laden')).toBeNull();
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    await vi.waitFor(() => expect(gespeichert).toHaveBeenCalledTimes(1));
    expect(JSON.parse(puts()[1].body!).stand).toBe(1900);
  });

  it('feldFehlerBeimFeld', async () => {
    speichern = () => json(400, { meldung: 'Ungültig: reihenNummer' });
    const { schliessen } = oeffnen();
    await screen.findByDisplayValue('Kafka_Der_Process');
    await fireEvent.input(feld('Nr.'), { target: { value: '2/3' } });
    await fireEvent.click(screen.getByRole('button', { name: 'Speichern' }));
    await vi.waitFor(() => expect(feld('Nr.').getAttribute('aria-invalid')).toBe('true'));
    const hinweis = document.getElementById(feld('Nr.').getAttribute('aria-describedby')!.split(' ').at(-1)!);
    expect(hinweis?.textContent).toBe('Ungültig: Nr.');
    // Die anderen Felder bleiben unmarkiert, das Blatt offen.
    expect(feld('Titel').getAttribute('aria-invalid')).toBeNull();
    expect(feld('Nr.').value).toBe('2/3');
    expect(schliessen).not.toHaveBeenCalled();
  });

  it('vorschlagFuerDateinamenTitelFuelltFeldOhneSpeichern', async () => {
    oeffnen();
    const knopf = await screen.findByRole('button', { name: 'Vorschlag: Kafka Der Process übernehmen' });
    await fireEvent.click(knopf);
    expect(feld('Titel').value).toBe('Kafka Der Process');
    expect(puts()).toHaveLength(0);
    // Titel ist jetzt sauber: Vorschlag verschwindet.
    expect(screen.queryByRole('button', { name: /Vorschlag/ })).toBeNull();
  });

  it('keinVorschlagBeiEchtemTitel', async () => {
    lesen = () => json(200, stand({ titel: 'Der Process' }));
    oeffnen();
    await screen.findByLabelText('Titel');
    expect(screen.queryByRole('button', { name: /Vorschlag/ })).toBeNull();
  });
});
