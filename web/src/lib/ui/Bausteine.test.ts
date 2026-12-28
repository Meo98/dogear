import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import { createRawSnippet } from 'svelte';
import Dialog from './Dialog.svelte';
import Kachel from './Kachel.svelte';
import Meldung, { meldung } from './Meldung.svelte';
import type { BuchKurz } from '../api/modelle';

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

const kinder = createRawSnippet(() => ({ render: () => '<p><input aria-label="Feld" /></p>' }));
const knoepfe = createRawSnippet(() => ({ render: () => '<span><button>OK</button></span>' }));

describe('Bausteine', () => {
  it('dialogEscSchliesstUndFokusBleibtDrin', async () => {
    const schliessen = vi.fn();
    render(Dialog, { props: { offen: true, titel: 'Frage', schliessen, kinder, knoepfe } });
    expect(screen.getByRole('heading', { name: 'Frage' })).toBeTruthy();
    const feld = screen.getByLabelText('Feld');
    const ok = screen.getByRole('button', { name: 'OK' });
    expect(document.activeElement).toBe(feld);
    ok.focus();
    await fireEvent.keyDown(ok, { key: 'Tab' });
    expect(document.activeElement).toBe(feld);
    await fireEvent.keyDown(feld, { key: 'Tab', shiftKey: true });
    expect(document.activeElement).toBe(ok);
    await fireEvent.keyDown(ok, { key: 'Escape' });
    expect(schliessen).toHaveBeenCalledTimes(1);
  });

  it('dialogGibtFokusBeimAbbauZurueck', () => {
    // Verschwindet der Dialog samt Seite (z. B. Navigation), soll der Fokus nicht im Nichts landen.
    const vorher = document.createElement('button');
    document.body.append(vorher);
    vorher.focus();
    const { unmount } = render(Dialog, { props: { offen: true, titel: 'Frage', schliessen: () => {}, kinder } });
    expect(document.activeElement).toBe(screen.getByLabelText('Feld'));
    unmount();
    expect(document.activeElement).toBe(vorher);
    vorher.remove();
  });

  it('dialogZuZeigtNichts', () => {
    render(Dialog, { props: { offen: false, titel: 'Frage', schliessen: () => {}, kinder } });
    expect(screen.queryByText('Frage')).toBeNull();
  });

  it('meldungVerschwindetNachVierSekunden', async () => {
    vi.useFakeTimers();
    render(Meldung);
    meldung('Gespeichert');
    await vi.advanceTimersByTimeAsync(0);
    expect(screen.getByText('Gespeichert')).toBeTruthy();
    await vi.advanceTimersByTimeAsync(3900);
    expect(screen.queryByText('Gespeichert')).toBeTruthy();
    await vi.advanceTimersByTimeAsync(200);
    expect(screen.queryByText('Gespeichert')).toBeNull();
  });

  it('kachelPlatzhalterWennCoverNichtLaedt', async () => {
    const buch: BuchKurz = {
      id: 'li_2',
      titel: 'Ohne Bild',
      autor: null,
      reihe: null,
      format: 'EPUB',
      hinzugefuegt: 0,
      fortschritt: 0.5,
      dauerSekunden: null,
    };
    const { container } = render(Kachel, { props: { buch } });
    const bild = container.querySelector('img')!;
    expect(bild.getAttribute('src')).toBe('/api/buch/li_2/cover');
    expect(bild.getAttribute('loading')).toBe('lazy');
    await fireEvent.error(bild);
    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('.ersatz')?.textContent).toBe('Ohne Bild');
    expect(screen.getByRole('progressbar').getAttribute('aria-valuenow')).toBe('50');
    // Kein Hörbuch: keine Restzeit.
    expect(screen.queryByText(/übrig/)).toBeNull();
  });
});
