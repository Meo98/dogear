import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import { createRawSnippet } from 'svelte';
import Rahmen from './Rahmen.svelte';
import { route, type Ziel } from '../router';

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
});
