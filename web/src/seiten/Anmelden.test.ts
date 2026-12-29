import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/svelte';
import Anmelden from './Anmelden.svelte';
import { gehe, route } from '../lib/router';
import { sitzung } from '../lib/sitzung.svelte';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

let antworten: (() => Response)[];

beforeEach(() => {
  antworten = [];
  sessionStorage.clear();
  sitzung.benutzer = null;
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => (antworten.shift() ?? (() => json(200, {})))()),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

async function ausfuellen(benutzer: string, passwort: string) {
  await fireEvent.input(screen.getByLabelText('Benutzername'), { target: { value: benutzer } });
  await fireEvent.input(screen.getByLabelText('Passwort'), { target: { value: passwort } });
  await fireEvent.click(screen.getByRole('button', { name: 'Anmelden' }));
}

describe('Anmelden', () => {
  it('falschesPasswortZeigtMeldung', async () => {
    gehe({ seite: 'anmelden' }, { zurueck: '/bibliothek' });
    antworten.push(() => json(401, { meldung: 'Benutzername oder Passwort falsch' }));
    render(Anmelden);
    await ausfuellen('leser', 'falsch');
    expect(await screen.findByText('Benutzername oder Passwort falsch')).toBeTruthy();
    expect(route.ziel).toEqual({ seite: 'anmelden' });
    expect(sitzung.benutzer).toBeNull();
    // Kein Server-URL-Feld: same-origin.
    expect(screen.queryByLabelText(/server/i)).toBeNull();
  });

  it('erfolgFuehrtZurueck', async () => {
    gehe({ seite: 'anmelden' }, { zurueck: '/buch/li_abc' });
    antworten.push(() => json(200, { benutzer: 'leser' }));
    render(Anmelden);
    await ausfuellen('leser', 'geheim');
    await vi.waitFor(() => expect(route.ziel).toEqual({ seite: 'buch', id: 'li_abc' }));
    expect(sitzung.benutzer).toBe('leser');
    expect(location.pathname).toBe('/buch/li_abc');
  });

  it('zuVieleVersucheZeigtWartezeit', async () => {
    gehe({ seite: 'anmelden' });
    const zuViele = (headers: Record<string, string>) => () =>
      new Response(JSON.stringify({ meldung: 'Zu viele Versuche – bitte später noch einmal' }), {
        status: 429,
        headers: { 'Content-Type': 'application/json', ...headers },
      });
    antworten.push(zuViele({ 'Retry-After': '600' }));
    render(Anmelden);
    await ausfuellen('leser', 'falsch');
    expect(await screen.findByText('Zu viele Versuche – bitte in 10 min noch einmal')).toBeTruthy();
    // Angebrochene Minuten zählen ganz.
    antworten.push(zuViele({ 'Retry-After': '61' }));
    await fireEvent.click(screen.getByRole('button', { name: 'Anmelden' }));
    expect(await screen.findByText('Zu viele Versuche – bitte in 2 min noch einmal')).toBeTruthy();
    // Ohne Header: die Meldung des Servers.
    antworten.push(zuViele({}));
    await fireEvent.click(screen.getByRole('button', { name: 'Anmelden' }));
    expect(await screen.findByText('Zu viele Versuche – bitte später noch einmal')).toBeTruthy();
    expect(sitzung.benutzer).toBeNull();
    expect(route.ziel).toEqual({ seite: 'anmelden' });
  });
});
