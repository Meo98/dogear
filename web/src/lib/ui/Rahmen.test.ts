import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import { createRawSnippet } from 'svelte';
import Rahmen from './Rahmen.svelte';
import { gehe, route, type Ziel } from '../router';
import { suchlauf } from '../../suche/suchlauf.svelte';
import rahmenQuelle from './Rahmen.svelte?raw';
import { cssRegel } from '../../../test/cssRegel';

const kinder = createRawSnippet(() => ({ render: () => '<p>Inhalt</p>' }));

function bildschirm(breit: boolean) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: query.includes('840px') ? breit : false,
    media: query,
    onchange: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  }));
}

function zeige(ziel: Ziel) {
  return render(Rahmen, { props: { ziel, kinder } });
}

describe('Rahmen', () => {
  beforeEach(() => history.replaceState(null, '', '/'));
  afterEach(() => {
    cleanup();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('schmalNavigationUnten', () => {
    bildschirm(false);
    zeige({ seite: 'start' });
    const nav = screen.getByRole('navigation', { name: 'Hauptnavigation' });
    expect(nav.dataset.lage).toBe('unten');
    for (const text of ['Start', 'Bibliothek', 'Suchen', 'Verlauf']) {
      expect(screen.getByRole('link', { name: text })).toBeTruthy();
    }
    expect(screen.getByRole('link', { name: 'Start' }).getAttribute('aria-current')).toBe('page');
    expect(screen.getByText('Inhalt')).toBeTruthy();
  });

  it('breitNavigationLinks', () => {
    bildschirm(true);
    zeige({ seite: 'bibliothek' });
    const nav = screen.getByRole('navigation', { name: 'Hauptnavigation' });
    expect(nav.dataset.lage).toBe('links');
    expect(screen.getByRole('link', { name: 'Bibliothek' }).getAttribute('href')).toBe('/bibliothek');
  });

  it('leserOhneNavigation', () => {
    bildschirm(true);
    for (const ziel of [
      { seite: 'lesen', id: 'abc' },
      { seite: 'hoeren', id: 'abc' },
      { seite: 'anmelden' },
    ] satisfies Ziel[]) {
      const { unmount } = zeige(ziel);
      expect(screen.queryByRole('navigation')).toBeNull();
      expect(screen.queryByRole('searchbox')).toBeNull();
      expect(screen.getByText('Inhalt')).toBeTruthy();
      unmount();
    }
  });

  it('sucheEnterNavigiert', async () => {
    bildschirm(false);
    zeige({ seite: 'start' });
    const feld = screen.getByRole('searchbox', { name: 'Suchen' });
    await fireEvent.input(feld, { target: { value: 'Kafka & Co' } });
    await fireEvent.keyDown(feld, { key: 'Enter' });
    expect(route.ziel).toEqual({ seite: 'suche', q: 'Kafka & Co' });
    expect(new URL(location.href).searchParams.get('q')).toBe('Kafka & Co');
    expect(location.pathname).toBe('/suche');
  });

  it('suchfeldSchrumpftSchmal', () => {
    // Bei 390 px war die Leiste 414 px breit (Mindestbreite des <input>), die ganze Seite lief über.
    // width 0 + flex 1: das Feld nimmt den Rest, trägt aber nichts zur Mindestbreite der Leiste bei.
    const regel = cssRegel(rahmenQuelle, '.suche');
    expect(regel['flex']).toBe('1');
    expect(regel['width']).toBe('0');
    expect(regel['min-width']).toBe('0');
  });

  it('suchseiteZeigtSuchtext', () => {
    bildschirm(false);
    zeige({ seite: 'suche', q: 'Der Proceß' });
    expect((screen.getByRole('searchbox', { name: 'Suchen' }) as HTMLInputElement).value).toBe('Der Proceß');
  });

  it('leereSuchseiteFokussiertFeld', () => {
    bildschirm(false);
    zeige({ seite: 'suche' });
    expect(document.activeElement).toBe(screen.getByRole('searchbox', { name: 'Suchen' }));
  });

  it('enterGleicherTextSuchtNeu', async () => {
    bildschirm(false);
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    zeige({ seite: 'suche', q: 'Kafka' });
    const laenge = history.length;
    const vorher = suchlauf.nr;
    await fireEvent.keyDown(screen.getByRole('searchbox', { name: 'Suchen' }), { key: 'Enter' });
    expect(suchlauf.nr).toBe(vorher + 1);
    expect(history.length).toBe(laenge);
  });

  it('aufSuchseiteErsetztEnter', async () => {
    bildschirm(false);
    gehe({ seite: 'suche', q: 'Kafka' }, undefined, true);
    zeige({ seite: 'suche', q: 'Kafka' });
    const laenge = history.length;
    const feld = screen.getByRole('searchbox', { name: 'Suchen' });
    await fireEvent.input(feld, { target: { value: 'Mann' } });
    await fireEvent.keyDown(feld, { key: 'Enter' });
    expect(route.ziel).toEqual({ seite: 'suche', q: 'Mann' });
    // Zurück führt nicht durch jede Suche.
    expect(history.length).toBe(laenge);
  });

  it('aufSuchseiteSuchtNachDerPause', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    bildschirm(false);
    gehe({ seite: 'suche' }, undefined, true);
    zeige({ seite: 'suche' });
    await fireEvent.input(screen.getByRole('searchbox', { name: 'Suchen' }), { target: { value: 'Kafka' } });
    await vi.advanceTimersByTimeAsync(300);
    expect(route.ziel).toEqual({ seite: 'suche' });
    await vi.advanceTimersByTimeAsync(200);
    expect(route.ziel).toEqual({ seite: 'suche', q: 'Kafka' });
  });

  it('ausserhalbDerSucheKeineEntprellung', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    bildschirm(false);
    gehe({ seite: 'start' }, undefined, true);
    zeige({ seite: 'start' });
    await fireEvent.input(screen.getByRole('searchbox', { name: 'Suchen' }), { target: { value: 'Kafka' } });
    await vi.advanceTimersByTimeAsync(1000);
    expect(route.ziel).toEqual({ seite: 'start' });
  });
});
