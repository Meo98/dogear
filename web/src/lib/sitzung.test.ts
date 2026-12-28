import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { abmelden, anmelden, sitzung } from './sitzung.svelte';
import { api } from './api/api';
import { gehe, route } from './router';
import { spieler } from '../hoeren/spieler.svelte';
import { verwaltung } from '../verwaltung/rechte.svelte';

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

let aufrufe: string[];

beforeEach(() => {
  aufrufe = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string) => {
      aufrufe.push(pfad);
      if (pfad === '/api/web/anmelden') return json(200, { benutzer: 'leser' });
      if (pfad === '/api/weiter') return json(401, {});
      if (pfad === '/api/verwaltung/rechte')
        return json(200, {
          admin: true,
          aendern: true,
          loeschen: true,
          hochladen: true,
          coverImBuchordner: false,
          absWebUrl: null,
        });
      // Nur Mock-Antworten; nie ein echter Server.
      return new Response(null, { status: 204 });
    }),
  );
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('sitzung', () => {
  it('abmeldenSpeichertErstDenHoerstand', async () => {
    // Der Hörstand braucht die Sitzung noch: erst beenden (speichern), dann abmelden.
    let fertig!: () => void;
    const beenden = vi.spyOn(spieler, 'beenden').mockImplementation(() => new Promise<void>((r) => (fertig = r)));
    const lauf = abmelden();
    await Promise.resolve();
    expect(beenden).toHaveBeenCalledTimes(1);
    expect(aufrufe).toEqual([]);
    fertig();
    await lauf;
    expect(aufrufe).toEqual(['/api/web/abmelden']);
    expect(sitzung.benutzer).toBeNull();
    expect(route.ziel).toEqual({ seite: 'anmelden' });
  });

  it('abmeldenAuchWennSpeichernScheitert', async () => {
    vi.spyOn(spieler, 'beenden').mockRejectedValue(new Error('weg'));
    await abmelden();
    expect(aufrufe).toEqual(['/api/web/abmelden']);
    expect(sitzung.benutzer).toBeNull();
  });

  it('abgelaufenErsetztDenEintrag', async () => {
    // Direkt geöffnete Leser-Adresse ohne Sitzung: nach der Anmeldung führt «Zurück» zur Detailseite,
    // nicht noch einmal auf dieselbe Leser-Adresse (die Anmeldung hängt keinen Eintrag an).
    history.replaceState(null, '', '/lesen/abc');
    gehe({ seite: 'lesen', id: 'abc' }, undefined, true);
    const laenge = history.length;
    await api.weiter().catch(() => {});
    expect(route.ziel).toEqual({ seite: 'anmelden' });
    expect(history.length).toBe(laenge);
    await anmelden('leser', 'geheim');
    expect(location.pathname).toBe('/lesen/abc');
    expect(history.length).toBe(laenge);
    expect((history.state as { intern: boolean }).intern).toBe(false);
  });

  it('anmeldenLaedtRechteAbmeldenVergisst', async () => {
    vi.spyOn(spieler, 'beenden').mockResolvedValue();
    await anmelden('leser', 'geheim');
    await vi.waitFor(() => expect(verwaltung.rechte.loeschen).toBe(true));
    expect(aufrufe).toContain('/api/verwaltung/rechte');
    await abmelden();
    expect(verwaltung.rechte.admin).toBe(false);
    expect(verwaltung.rechte.loeschen).toBe(false);
  });
});
