import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { absLink, irgendeinRecht, kann, KEINE, rechteLaden, rechteZuruecksetzen, verwaltung } from './rechte.svelte';
import { FAEHIGKEIT, type VerwaltungsRechte } from '../lib/api/modelle';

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

let antwort: () => Response | Promise<Response>;
let aufrufe: string[];

beforeEach(() => {
  aufrufe = [];
  antwort = () => json(200, ALLE);
  // Nur Mock-Antworten; nie ein echter Server.
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string) => {
      aufrufe.push(pfad);
      return antwort();
    }),
  );
});

afterEach(() => {
  rechteZuruecksetzen();
  vi.unstubAllGlobals();
});

describe('rechte', () => {
  it('ladenSetztRechte', async () => {
    await rechteLaden();
    expect(aufrufe).toEqual(['/api/verwaltung/rechte']);
    expect(verwaltung.rechte).toEqual(ALLE);
    expect(irgendeinRecht()).toBe(true);
    rechteZuruecksetzen();
    expect(verwaltung.rechte).toEqual(KEINE);
    expect(irgendeinRecht()).toBe(false);
  });

  it('fehlerHeisstKeine', async () => {
    await expect(rechteLaden()).resolves.toBe(true);
    expect(irgendeinRecht()).toBe(true);
    // Serverfehler, kein JSON und Netzfehler: jeweils KEINE, ohne Ausnahme nach aussen, und als Ladefehler gemeldet.
    for (const f of [
      () => json(500, { meldung: 'kaputt' }),
      () => new Response('<html>', { status: 200 }),
      () => Promise.reject(new TypeError('Failed to fetch')),
      () => new Response('<html>Bad Gateway</html>', { status: 502 }),
    ]) {
      verwaltung.rechte = ALLE;
      antwort = f;
      await expect(rechteLaden()).resolves.toBe(false);
      expect(verwaltung.rechte).toEqual(KEINE);
    }
  });

  it('verweigertIstKeinLadefehler', async () => {
    // 403 ist eine Antwort des Servers: wirklich keine Berechtigung, kein «Nochmals».
    verwaltung.rechte = ALLE;
    antwort = () => json(403, { meldung: 'Keine Berechtigung' });
    await expect(rechteLaden()).resolves.toBe(true);
    expect(verwaltung.rechte).toEqual(KEINE);
  });

  it('veralteteAntwortNachZuruecksetzenZaehltNicht', async () => {
    let fertig!: (r: Response) => void;
    antwort = () => new Promise<Response>((r) => (fertig = r));
    const lauf = rechteLaden();
    // Abgemeldet, bevor die Antwort kommt: die Rechte des alten Kontos bleiben weg.
    rechteZuruecksetzen();
    fertig(json(200, ALLE));
    await lauf;
    expect(verwaltung.rechte).toEqual(KEINE);
  });

  it('kannOhneFaehigkeitenFalse', async () => {
    // Alter Server (ABS-Betrieb) ohne Feld `faehigkeiten`: nichts davon wird angeboten.
    const alt: Record<string, unknown> = { ...ALLE };
    delete alt.faehigkeiten;
    antwort = () => json(200, alt);
    await rechteLaden();
    expect(verwaltung.rechte.faehigkeiten).toEqual([]);
    for (const f of Object.values(FAEHIGKEIT)) expect(kann(f), f).toBe(false);
    // Ein kaputtes Feld zählt wie ein fehlendes.
    antwort = () => json(200, { ...ALLE, faehigkeiten: 'konto' });
    await rechteLaden();
    expect(kann(FAEHIGKEIT.KONTO)).toBe(false);
    expect(KEINE.faehigkeiten).toEqual([]);
  });

  it('kannKonto', async () => {
    antwort = () => json(200, { ...ALLE, faehigkeiten: [FAEHIGKEIT.KONTO, FAEHIGKEIT.IGNORIERLISTE] });
    await rechteLaden();
    expect(kann(FAEHIGKEIT.KONTO)).toBe(true);
    expect(kann(FAEHIGKEIT.IGNORIERLISTE)).toBe(true);
    expect(kann(FAEHIGKEIT.KONTEN)).toBe(false);
    expect(kann(FAEHIGKEIT.EIGENE_ANBIETER)).toBe(false);
    // Abgemeldet: keine Fähigkeit mehr.
    rechteZuruecksetzen();
    expect(kann(FAEHIGKEIT.KONTO)).toBe(false);
  });

  it('irgendeinRechtNurAdminAendernLoeschen', () => {
    verwaltung.rechte = { ...KEINE, hochladen: true, absWebUrl: 'https://abs.test' };
    expect(irgendeinRecht()).toBe(false);
    for (const r of ['admin', 'aendern', 'loeschen'] as const) {
      verwaltung.rechte = { ...KEINE, [r]: true };
      expect(irgendeinRecht(), r).toBe(true);
    }
  });

  it('absLinkBuchUndBibliothek', () => {
    verwaltung.rechte = ALLE;
    expect(absLink('li_1')).toBe('https://abs.test/audiobookshelf/item/li_1');
    expect(absLink()).toBe('https://abs.test/audiobookshelf/config/libraries');
    // Schrägstrich am Ende und eine böse ID ändern das Ziel nicht.
    verwaltung.rechte = { ...ALLE, absWebUrl: 'https://abs.test/audiobookshelf/' };
    expect(absLink('li_1')).toBe('https://abs.test/audiobookshelf/item/li_1');
    expect(absLink('../x')).toBe('https://abs.test/audiobookshelf/item/..%2Fx');
  });

  it('ohneUrlKeinLink', () => {
    verwaltung.rechte = { ...ALLE, absWebUrl: null };
    expect(absLink('li_1')).toBeNull();
    expect(absLink()).toBeNull();
    // Nur http(s): eine falsch gesetzte Adresse wird nie zum Skript-Link.
    for (const url of ['javascript:alert(1)', '', 'kein url', 'ftp://abs.test']) {
      verwaltung.rechte = { ...ALLE, absWebUrl: url };
      expect(absLink('li_1'), url).toBeNull();
    }
  });
});
