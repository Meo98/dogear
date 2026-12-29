import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/svelte';
import Verwaltung from './Verwaltung.svelte';
import AbgleichBlatt from '../verwaltung/AbgleichBlatt.svelte';
import { abgleich } from '../verwaltung/abgleich.svelte';
import Meldung from '../lib/ui/Meldung.svelte';
import KontoMenue from '../lib/ui/KontoMenue.svelte';
import { gehe } from '../lib/router';
import { rechteZuruecksetzen, verwaltung } from '../verwaltung/rechte.svelte';
import { FAEHIGKEIT, type BuchKurz, type VerwaltungsEintrag, type VerwaltungsRechte, type VerwaltungUebersicht } from '../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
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
const KEINE: VerwaltungsRechte = { ...ALLE, admin: false, aendern: false, loeschen: false, hochladen: false };

function eintrag(id: string, titel: string, pfad: string, fehlt = false): VerwaltungsEintrag {
  const buch: BuchKurz = {
    id,
    titel,
    autor: 'Franz Kafka',
    reihe: null,
    format: 'EPUB',
    hinzugefuegt: 1,
    fortschritt: null,
    dauerSekunden: null,
  };
  return { buch, pfad, fehlt, ungueltig: false };
}

const VOLL: VerwaltungUebersicht = {
  fehlend: [eintrag('li_f', 'Das Schloss', 'Kafka/Das Schloss', true)],
  doppelt: [[eintrag('li_d1', 'Der Process', 'Kafka/Process'), eintrag('li_d2', 'Der Process', 'Kafka/Process (1)')]],
  dateinamenTitel: [eintrag('li_n', 'Kafka_Amerika', 'Kafka/Kafka_Amerika.epub')],
};

type Aufruf = { pfad: string; methode: string };

let rechte: () => Response;
let uebersicht: () => Response;
let antwortAuf: Record<string, () => Response>;
let aufrufe: Aufruf[];

const anzahl = (methode: string, pfad: string) =>
  aufrufe.filter((a) => a.methode === methode && a.pfad === pfad).length;
const loeschungen = () => aufrufe.filter((a) => a.methode === 'DELETE');

beforeEach(() => {
  gehe({ seite: 'verwaltung' }, undefined, true);
  aufrufe = [];
  rechte = () => json(200, ALLE);
  uebersicht = () => json(200, VOLL);
  antwortAuf = {};
  // Nur Mock-Antworten; nie ein echter Server und nie ein echtes Entfernen oder Scannen.
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      aufrufe.push({ pfad, methode });
      const eigene = antwortAuf[`${methode} ${pfad}`];
      if (eigene) return eigene();
      if (methode === 'GET' && pfad === '/api/verwaltung/rechte') return rechte();
      if (methode === 'GET' && pfad === '/api/verwaltung/uebersicht') return uebersicht();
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

function zeigen() {
  render(Meldung);
  render(Verwaltung);
}

/** Öffnet den Entfernen-Dialog des fehlenden Eintrags und liefert den Dialog. */
async function entfernenOeffnen(): Promise<HTMLElement> {
  const zeile = (await screen.findByText('Das Schloss')).closest('li') as HTMLElement;
  await fireEvent.click(within(zeile).getByRole('button', { name: 'Eintrag entfernen' }));
  return screen.findByRole('dialog');
}

describe('Verwaltung', () => {
  it('abschnitteNachRecht', async () => {
    // Nur löschen: Listen mit «Eintrag entfernen», aber kein Scan und kein «Abgleichen».
    rechte = () => json(200, { ...KEINE, loeschen: true });
    zeigen();
    expect(await screen.findByText('Das Schloss')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Fehlende Einträge' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Doppelte Einträge' })).toBeTruthy();
    expect(screen.getAllByRole('button', { name: 'Eintrag entfernen' })).toHaveLength(3);
    expect(screen.queryByRole('button', { name: 'Jetzt scannen' })).toBeNull();
    expect(screen.queryByRole('heading', { name: 'Titel aus Dateinamen' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Abgleichen' })).toBeNull();
    // Zeile: Titel führt zum Buch, Pfad klein darunter.
    expect(screen.getByRole('link', { name: 'Das Schloss' }).getAttribute('href')).toBe('/buch/li_f');
    expect(screen.getByText('Kafka/Das Schloss')).toBeTruthy();
    expect(
      screen.getByRole('link', { name: 'In Audiobookshelf öffnen' }).getAttribute('href'),
    ).toBe('https://abs.test/audiobookshelf/config/libraries');
    cleanup();

    // Admin mit Ändern, ohne Löschen: Scan und «Abgleichen», nirgends «Eintrag entfernen».
    rechte = () => json(200, { ...KEINE, admin: true, aendern: true, absWebUrl: null });
    zeigen();
    expect(await screen.findByRole('button', { name: 'Jetzt scannen' })).toBeTruthy();
    expect(await screen.findByRole('button', { name: 'Abgleichen' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Eintrag entfernen' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'In Audiobookshelf öffnen' })).toBeNull();
    cleanup();

    // Ohne Recht: keine Übersicht vom Server, nur der Hinweis.
    aufrufe = [];
    rechte = () => json(200, KEINE);
    zeigen();
    expect(await screen.findByText('Keine Berechtigung')).toBeTruthy();
    expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(0);
  });

  it('rechteLadefehlerMitNochmals', async () => {
    // Netz oder 5xx: nicht «Keine Berechtigung», sondern ein Ladefehler mit «Nochmals».
    rechte = () => json(500, { meldung: 'kaputt' });
    zeigen();
    expect(await screen.findByText('Rechte konnten nicht geladen werden')).toBeTruthy();
    expect(screen.queryByText('Keine Berechtigung')).toBeNull();
    expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(0);

    rechte = () => json(200, ALLE);
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    expect(await screen.findByText('Das Schloss')).toBeTruthy();
    expect(anzahl('GET', '/api/verwaltung/rechte')).toBe(2);
    expect(screen.queryByText('Rechte konnten nicht geladen werden')).toBeNull();
    cleanup();

    // Netzfehler ebenso.
    rechte = () => {
      throw new TypeError('Failed to fetch');
    };
    zeigen();
    expect(await screen.findByText('Rechte konnten nicht geladen werden')).toBeTruthy();
    expect(screen.queryByText('Keine Berechtigung')).toBeNull();
  });

  it('nachScanHinweisUndNeuLaden', async () => {
    antwortAuf['POST /api/verwaltung/scan'] = () => new Response(null, { status: 202 });
    zeigen();
    expect(screen.queryByText('Scan läuft – Liste in ein paar Sekunden neu laden')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Neu laden' })).toBeNull();
    await fireEvent.click(await screen.findByRole('button', { name: 'Jetzt scannen' }));
    expect(await screen.findByText('Scan läuft – Liste in ein paar Sekunden neu laden')).toBeTruthy();
    expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(1);
    await fireEvent.click(screen.getByRole('button', { name: 'Neu laden' }));
    await vi.waitFor(() => expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(2));
  });

  it('keinScanHinweisBeiFehler', async () => {
    antwortAuf['POST /api/verwaltung/scan'] = () => json(503, { meldung: 'Prüfmodus: nur lesen' });
    zeigen();
    await fireEvent.click(await screen.findByRole('button', { name: 'Jetzt scannen' }));
    expect(await screen.findByText('Prüfmodus: nur lesen')).toBeTruthy();
    expect(screen.queryByText('Scan läuft – Liste in ein paar Sekunden neu laden')).toBeNull();
  });

  it('doppelteGruppenStabilerSchluessel', async () => {
    const a = [eintrag('li_a1', 'Amerika', 'Kafka/Amerika'), eintrag('li_a2', 'Amerika', 'Kafka/Amerika (1)')];
    const b = [eintrag('li_b1', 'Der Process', 'Kafka/Process'), eintrag('li_b2', 'Der Process', 'Kafka/Process (1)')];
    uebersicht = () => json(200, { ...VOLL, doppelt: [a, b] });
    antwortAuf['POST /api/verwaltung/scan'] = () => new Response(null, { status: 202 });
    zeigen();
    const vorher = (await screen.findByText('Kafka/Process (1)')).closest('ul');
    // Die erste Gruppe ist weg: die Gruppe «Der Process» bleibt dasselbe Element (Schlüssel = erste Buch-ID).
    uebersicht = () => json(200, { ...VOLL, doppelt: [b] });
    await fireEvent.click(screen.getByRole('button', { name: 'Jetzt scannen' }));
    await fireEvent.click(await screen.findByRole('button', { name: 'Neu laden' }));
    await vi.waitFor(() => expect(screen.queryByText('Kafka/Amerika')).toBeNull());
    expect(screen.getByText('Kafka/Process (1)').closest('ul')).toBe(vorher);
  });

  it('entfernenNurNachBestaetigung', async () => {
    antwortAuf['DELETE /api/verwaltung/eintrag/li_f?grund=fehlt'] = () => new Response(null, { status: 204 });
    zeigen();
    let dialog = await entfernenOeffnen();
    expect(loeschungen()).toHaveLength(0);
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Abbrechen' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(loeschungen()).toHaveLength(0);

    dialog = await entfernenOeffnen();
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Eintrag entfernen' }));
    await vi.waitFor(() => expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(2));
    expect(loeschungen().map((a) => a.pfad)).toEqual(['/api/verwaltung/eintrag/li_f?grund=fehlt']);
    expect(screen.queryByRole('dialog')).toBeNull();

    // Ein Doppelter wird mit seinem eigenen Grund entfernt.
    antwortAuf['DELETE /api/verwaltung/eintrag/li_d2?grund=doppelt'] = () => new Response(null, { status: 204 });
    const zeile = (await screen.findByText('Kafka/Process (1)')).closest('li') as HTMLElement;
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Eintrag entfernen' }));
    await fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Eintrag entfernen' }));
    await vi.waitFor(() => expect(loeschungen()).toHaveLength(2));
    expect(loeschungen()[1].pfad).toBe('/api/verwaltung/eintrag/li_d2?grund=doppelt');
  });

  it('entfernenDialogNenntScan', async () => {
    zeigen();
    const dialog = await entfernenOeffnen();
    expect(within(dialog).getByRole('heading', { name: 'Eintrag entfernen?' })).toBeTruthy();
    const text = dialog.textContent ?? '';
    expect(text).toContain('beim nächsten Scan wieder');
    // V3a: ehrlich sagen, was verloren geht.
    expect(text).toContain('Der Eintrag wird entfernt, die Dateien bleiben.');
    expect(text).toContain('Lesestand aller Konten, Sammlungen und Playlists zu diesem Eintrag gehen verloren.');
    expect(text).toContain('Das Schloss');
  });

  it('entfernenDialogEigeneKonten', async () => {
    // Unter eigenen Konten: Ignorierliste statt «erscheint wieder», und keine ABS-Sammlungen.
    rechte = () => json(200, { ...ALLE, faehigkeiten: [FAEHIGKEIT.IGNORIERLISTE] });
    zeigen();
    const dialog = await entfernenOeffnen();
    const text = dialog.textContent ?? '';
    expect(text).toContain('Der Eintrag verschwindet aus der Bibliothek, die Dateien bleiben.');
    expect(text).toContain('Der Lesestand aller Konten zu diesem Eintrag geht verloren.');
    expect(text).toContain('Er kommt auf die Ignorierliste und erscheint beim Scan nicht wieder');
    expect(text).not.toContain('Sammlungen und Playlists');
    expect(text).not.toContain('beim nächsten Scan wieder');
    expect(text).toContain('Das Schloss');
  });

  it('scanMeldung', async () => {
    antwortAuf['POST /api/verwaltung/scan'] = () => new Response(null, { status: 202 });
    zeigen();
    await fireEvent.click(await screen.findByRole('button', { name: 'Jetzt scannen' }));
    expect(
      await screen.findByText('Scan gestartet – neue und fehlende Bücher erscheinen nach einigen Minuten.'),
    ).toBeTruthy();
    expect(anzahl('POST', '/api/verwaltung/scan')).toBe(1);

    // Prüfmodus: die Meldung des Servers erscheint.
    antwortAuf['POST /api/verwaltung/scan'] = () => json(503, { meldung: 'Prüfmodus: nur lesen' });
    await fireEvent.click(screen.getByRole('button', { name: 'Jetzt scannen' }));
    expect(await screen.findByText('Prüfmodus: nur lesen')).toBeTruthy();
  });

  it('konflikt409LaedtNeu', async () => {
    antwortAuf['DELETE /api/verwaltung/eintrag/li_f?grund=fehlt'] = () =>
      json(409, { meldung: 'Eintrag hat sich geändert – Liste neu laden' });
    zeigen();
    const dialog = await entfernenOeffnen();
    expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(1);
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Eintrag entfernen' }));
    expect(await screen.findByText('Eintrag hat sich geändert – Liste neu laden')).toBeTruthy();
    await vi.waitFor(() => expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(2));
  });

  it('nach403RechteNeu', async () => {
    antwortAuf['DELETE /api/verwaltung/eintrag/li_f?grund=fehlt'] = () => json(403, { meldung: 'Keine Berechtigung' });
    zeigen();
    const dialog = await entfernenOeffnen();
    expect(anzahl('GET', '/api/verwaltung/rechte')).toBe(1);
    // In ABS inzwischen entzogen: die neuen Rechte haben kein Löschen mehr.
    rechte = () => json(200, { ...ALLE, loeschen: false });
    await fireEvent.click(within(dialog).getByRole('button', { name: 'Eintrag entfernen' }));
    expect(await screen.findByText('Keine Berechtigung')).toBeTruthy();
    await vi.waitFor(() => expect(anzahl('GET', '/api/verwaltung/rechte')).toBe(2));
    await vi.waitFor(() => expect(screen.queryByRole('button', { name: 'Eintrag entfernen' })).toBeNull());
    // Kein «Audiobookshelf antwortet nicht».
    expect(screen.queryByText(/antwortet nicht/)).toBeNull();
  });

  it('leereAbschnitte', async () => {
    uebersicht = () => json(200, { fehlend: [], doppelt: [], dateinamenTitel: [] });
    zeigen();
    expect(await screen.findByText('Keine fehlenden Einträge')).toBeTruthy();
    expect(screen.getByText('Keine doppelten Einträge')).toBeTruthy();
    expect(screen.getByText('Alle Titel sehen gut aus')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Jetzt scannen' })).toBeTruthy();
  });

  it('abgleichenMitAnzeigetitelLaedtListeNeu', async () => {
    // Die Liste trägt den Anzeigetitel (Unterstriche schon zu Leerzeichen); mit ihm wird gesucht.
    uebersicht = () =>
      json(200, { ...VOLL, dateinamenTitel: [eintrag('li_n', 'Kafka Amerika', 'Kafka/Kafka_Amerika.epub')] });
    const suche = new URLSearchParams({ anbieter: 'openlibrary', titel: 'Kafka Amerika', autor: 'Franz Kafka' });
    const treffer = {
      trefferId: 't1',
      anbieter: 'openlibrary',
      titel: 'Amerika',
      untertitel: null,
      autoren: 'Franz Kafka',
      jahr: null,
      reihe: null,
      reihenNummer: null,
      beschreibung: null,
      hatCover: false,
    };
    const stand = { buchId: 'li_n', titel: 'Kafka_Amerika', autoren: [], reihe: null, reihenNummer: null, beschreibung: null, stand: 5 };
    antwortAuf['GET /api/verwaltung/buch/li_n/metadaten'] = () => json(200, stand);
    antwortAuf[`GET /api/verwaltung/buch/li_n/treffer?${suche}`] = () => json(200, [treffer]);
    antwortAuf['POST /api/verwaltung/buch/li_n/abgleich'] = () => json(200, { ...stand, stand: 6 });
    zeigen();
    render(AbgleichBlatt);
    const zeile = (await screen.findByText('Kafka/Kafka_Amerika.epub')).closest('li') as HTMLElement;
    await fireEvent.click(within(zeile).getByRole('button', { name: 'Abgleichen' }));
    const dialog = await screen.findByRole('dialog', { name: 'Metadaten abgleichen' });
    const trefferZeile = (await within(dialog).findByText('Amerika')).closest('li') as HTMLElement;
    expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(1);
    await fireEvent.click(within(trefferZeile).getByRole('button', { name: 'Übernehmen' }));
    await vi.waitFor(() => expect(anzahl('GET', '/api/verwaltung/uebersicht')).toBe(2));
    expect(anzahl('POST', '/api/verwaltung/buch/li_n/abgleich')).toBe(1);
  });

  it('kontoMenueNurMitRecht', async () => {
    render(KontoMenue);
    await fireEvent.click(screen.getByRole('button', { name: 'Konto' }));
    expect(screen.queryByRole('menuitem', { name: 'Verwaltung' })).toBeNull();
    // Nur hochladen reicht nicht.
    verwaltung.rechte = { ...KEINE, hochladen: true };
    await Promise.resolve();
    expect(screen.queryByRole('menuitem', { name: 'Verwaltung' })).toBeNull();
    verwaltung.rechte = { ...KEINE, aendern: true };
    const link = await screen.findByRole('menuitem', { name: 'Verwaltung' });
    expect(link.getAttribute('href')).toBe('/verwaltung');
  });
});
