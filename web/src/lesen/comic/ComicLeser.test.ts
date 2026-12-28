import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import ComicLeser from './ComicLeser.svelte';
import type { ComicInhalt, Fortschritt } from '../../lib/api/modelle';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function inhalt(anzahl: number): ComicInhalt {
  return { buchId: 'c1', seiten: Array.from({ length: anzahl }, (_, i) => ({ index: i, name: `${i}.jpg` })) };
}

function stand(seite: number): Fortschritt {
  return {
    buchId: 'c1',
    anteil: 0.1,
    locator: `{"typ":"comic","seite":${seite}}`,
    fertig: false,
    aktualisiert: 1,
    sekunden: null,
  };
}

/** Bildschirm hoch (Einzelseite) oder quer (Doppelseite). */
function bildschirm(quer: boolean) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: query.includes('landscape') ? quer : false,
    media: query,
    onchange: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  }));
}

let anzahl: number;
let fortschritt: () => Response;
let puts: string[];
/** Alle Bild-Adressen, die vorgeladen wurden (`new Image().src`). */
let vorgeladen: string[];

beforeEach(() => {
  anzahl = 4;
  fortschritt = () => new Response(null, { status: 204 });
  puts = [];
  vorgeladen = [];
  bildschirm(false);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      if (methode === 'GET' && pfad === '/api/buch/c1/comic') return json(200, inhalt(anzahl));
      if (methode === 'GET' && pfad === '/api/buch/c1/fortschritt') return fortschritt();
      if (methode === 'PUT' && pfad === '/api/buch/c1/fortschritt') {
        puts.push(init.body as string);
        return new Response(null, { status: 204 });
      }
      return json(404, { meldung: 'unbekannt' });
    }),
  );
  vi.stubGlobal(
    'Image',
    class {
      set src(url: string) {
        vorgeladen.push(url);
      }
    },
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const seitenUrl = (i: number) => `/api/buch/c1/comic/seite/${i}?groesse=gross`;
/** Seitennummern (0-basiert) aus Bild-Adressen. */
const nummern = (urls: string[]) =>
  [...new Set(urls.map((u) => Number(/seite\/(\d+)/.exec(u)![1])))].sort((a, b) => a - b);
const sichtbar = () => screen.queryAllByRole('img').map((b) => b.getAttribute('src')!);

async function zeige() {
  render(ComicLeser, { props: { id: 'c1', titel: 'Asterix' } });
  await screen.findAllByRole('img');
}

describe('ComicLeser', () => {
  it('startetBeiGespeicherterSeite', async () => {
    fortschritt = () => json(200, stand(2));
    await zeige();
    expect(sichtbar()).toEqual([seitenUrl(2)]);
    expect(screen.getByRole('img', { name: 'Seite 3' })).toBeTruthy();
  });

  it('pfeilRechtsBlaettertUndSpeichert', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    await zeige();
    // Der Start allein schreibt nichts (C10: erst nach dem ersten Sprung melden).
    await vi.advanceTimersByTimeAsync(3000);
    expect(puts).toEqual([]);
    await fireEvent.keyDown(window, { key: 'ArrowRight' });
    expect(sichtbar()).toEqual([seitenUrl(1)]);
    await vi.advanceTimersByTimeAsync(2000);
    expect(puts).toEqual(['{"anteil":0.5,"locator":"{\\"typ\\":\\"comic\\",\\"seite\\":1}","fertig":null}']);
    await fireEvent.keyDown(window, { key: 'ArrowLeft' });
    expect(sichtbar()).toEqual([seitenUrl(0)]);
  });

  it('letzteSeiteFertig', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    fortschritt = () => json(200, stand(2));
    await zeige();
    await fireEvent.keyDown(window, { key: 'ArrowRight' });
    await vi.advanceTimersByTimeAsync(2000);
    expect(puts.map((p) => JSON.parse(p))).toEqual([
      { anteil: 1, locator: '{"typ":"comic","seite":3}', fertig: true },
    ]);
    // Hinter der letzten Seite geht es nicht weiter.
    await fireEvent.keyDown(window, { key: 'ArrowRight' });
    expect(sichtbar()).toEqual([seitenUrl(3)]);
  });

  it('laedtNurSichtbareUndZweiVoraus', async () => {
    anzahl = 20;
    fortschritt = () => json(200, stand(5));
    await zeige();
    const angezeigt = sichtbar();
    expect(nummern([...angezeigt, ...vorgeladen])).toEqual([5, 6, 7]);
    await fireEvent.keyDown(window, { key: 'ArrowRight' });
    angezeigt.push(...sichtbar());
    expect(nummern(angezeigt)).toEqual([5, 6]);
    expect(nummern([...angezeigt, ...vorgeladen])).toEqual([5, 6, 7, 8]);
    expect(vorgeladen.every((u) => u.endsWith('?groesse=gross'))).toBe(true);
  });

  it('querZeigtDoppelseiteUndBehaeltDieSeite', async () => {
    bildschirm(true);
    anzahl = 6;
    fortschritt = () => json(200, stand(3));
    await zeige();
    expect(sichtbar()).toEqual([seitenUrl(3), seitenUrl(4)]);
    expect(nummern(vorgeladen)).toEqual([5]);
  });

  it('leisteMitSeitenangabeUndRegler', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    fortschritt = () => json(200, stand(1));
    await zeige();
    expect(screen.queryByText('Seite 2 von 4')).toBeNull();
    // Antippen in der Mitte blendet die Leiste ein.
    await fireEvent.click(screen.getByTestId('buehne'), { clientX: window.innerWidth / 2, clientY: 100 });
    await vi.advanceTimersByTimeAsync(300);
    expect(screen.getByText('Seite 2 von 4')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Zurück' })).toBeTruthy();
    const regler = screen.getByRole('slider', { name: 'Seitenregler' });
    await fireEvent.input(regler, { target: { value: '3' } });
    await fireEvent.change(regler, { target: { value: '3' } });
    expect(sichtbar()).toEqual([seitenUrl(3)]);
    expect(screen.getByText('Seite 4 von 4')).toBeTruthy();
  });

  it('antippenRechtsBlaettert', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    await zeige();
    await fireEvent.click(screen.getByTestId('buehne'), { clientX: window.innerWidth - 5, clientY: 100 });
    await vi.advanceTimersByTimeAsync(300);
    expect(sichtbar()).toEqual([seitenUrl(1)]);
  });

  it('standLadefehlerOhneSpeichern', async () => {
    // C15: ohne geladenen Stand würde Seite 1 den echten Stand überschreiben.
    fortschritt = () => json(500, { meldung: 'kaputt' });
    render(ComicLeser, { props: { id: 'c1', titel: 'Asterix' } });
    expect(await screen.findByText('Lesestand konnte nicht geladen werden')).toBeTruthy();
    expect(screen.queryAllByRole('img')).toEqual([]);
    await fireEvent.keyDown(window, { key: 'ArrowRight' });
    expect(puts).toEqual([]);
    fortschritt = () => json(200, stand(2));
    await fireEvent.click(screen.getByRole('button', { name: 'Nochmals' }));
    await screen.findAllByRole('img');
    expect(sichtbar()).toEqual([seitenUrl(2)]);
  });

  it('antippenAmRandOhneVerzoegerung', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    await zeige();
    const buehne = screen.getByTestId('buehne');
    await fireEvent.click(buehne, { clientX: window.innerWidth - 5, clientY: 100 });
    expect(sichtbar()).toEqual([seitenUrl(1)]);
    await fireEvent.click(buehne, { clientX: 5, clientY: 100 });
    expect(sichtbar()).toEqual([seitenUrl(0)]);
    // Die Mitte wartet, ob ein Doppelklick (Zoom) folgt.
    await fireEvent.click(buehne, { clientX: window.innerWidth / 2, clientY: 100 });
    expect(screen.queryByRole('slider', { name: 'Seitenregler' })).toBeNull();
    await vi.advanceTimersByTimeAsync(300);
    expect(screen.getByRole('slider', { name: 'Seitenregler' })).toBeTruthy();
  });

  it('zurueckOhneAppVerlaufZurDetailseite', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    history.replaceState(null, '', '/lesen/c1');
    await zeige();
    await fireEvent.click(screen.getByTestId('buehne'), { clientX: window.innerWidth / 2, clientY: 100 });
    await vi.advanceTimersByTimeAsync(300);
    await fireEvent.click(screen.getByRole('button', { name: 'Zurück' }));
    expect(location.pathname).toBe('/buch/c1');
  });

  it('zeigerWirdGefangen', async () => {
    await zeige();
    const buehne = screen.getByTestId('buehne');
    const fangen = vi.fn();
    buehne.setPointerCapture = fangen;
    await fireEvent.pointerDown(buehne, { pointerId: 7, clientX: 10, clientY: 10, button: 0, pointerType: 'touch' });
    expect(fangen).toHaveBeenCalledWith(7);
  });

  it('verschiebungBeiGroessenaenderungGeklemmt', async () => {
    await zeige();
    const buehne = screen.getByTestId('buehne');
    let r = { left: 0, top: 0, width: 400, height: 600 };
    buehne.getBoundingClientRect = () => ({ ...r, right: r.width, bottom: r.height, x: 0, y: 0 }) as DOMRect;
    // Doppelklick in der Ecke: Zoom 2.5 um (0, 0), die Seite verschiebt sich weit nach rechts unten.
    await fireEvent.dblClick(buehne, { clientX: 0, clientY: 0 });
    const seiten = buehne.querySelector('.seiten') as HTMLElement;
    const verschiebung = () => /translate\((-?[\d.]+)px, (-?[\d.]+)px\)/.exec(seiten.style.transform)!.slice(1).map(Number);
    expect(verschiebung()).toEqual([300, 450]);
    r = { left: 0, top: 0, width: 100, height: 100 };
    await fireEvent(window, new Event('resize'));
    expect(verschiebung()).toEqual([75, 75]);
  });
});
