import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/svelte';
import type { Locator } from '@readium/shared';
import fixture from '../../../test/fixtures/locator-kotlin-verwandlung.json';
import leserQuelle from './EpubLeser.svelte?raw';
import { cssRegel } from '../../../test/cssRegel';
import type { Fortschritt } from '../../lib/api/modelle';

// Der Navigator wird ersetzt: er merkt sich Start-Locator und Zuhörer, `load` gibt `ladeErgebnis`.
const nav = vi.hoisted(() => ({
  erzeugt: [] as { start: unknown; zuhoerer: { positionChanged: (l: unknown) => void } }[],
  ladeErgebnis: true as boolean,
  ladeSperre: null as Promise<void> | null,
  aktuell: undefined as unknown,
  spruenge: [] as unknown[],
}));

vi.mock('@readium/navigator', () => ({
  EpubPreferences: class {
    constructor(readonly p: unknown) {}
  },
  EpubNavigator: class {
    constructor(_c: HTMLElement, _p: unknown, zuhoerer: never, _pos: unknown, start: unknown) {
      nav.erzeugt.push({ start, zuhoerer });
    }
    async load() {
      if (nav.ladeSperre) await nav.ladeSperre;
      return nav.ladeErgebnis;
    }
    get currentLocator() {
      return nav.aktuell;
    }
    go(l: unknown, _a: boolean, cb: (ok: boolean) => void) {
      nav.spruenge.push(l);
      cb(true);
    }
    async destroy() {}
    submitPreferences() {
      return Promise.resolve();
    }
  },
}));

const pub = vi.hoisted(() => ({ fehler: null as number | null }));
vi.mock('./readium', async (original) => {
  const echt = await original<typeof import('./readium')>();
  return {
    ...echt,
    publikationLaden: vi.fn(async () => {
      if (pub.fehler !== null) throw new echt.PublikationFehler(pub.fehler);
      return { manifest: { toc: { items: [] } }, positionsFromManifest: async () => [] };
    }),
  };
});

const { default: EpubLeser } = await import('./EpubLeser.svelte');
const { Locator: L } = await import('@readium/shared');

const KAPITEL = 'OEBPS/380337140494991823_22367-h-0.htm.xhtml';
const locator = (totalProgression?: number) =>
  L.deserialize({
    href: KAPITEL,
    type: 'application/xhtml+xml',
    locations: { fragments: [], progression: 0.1, position: 4, ...(totalProgression !== undefined ? { totalProgression } : {}) },
  }) as Locator;

let fortschritt: () => Response;
let puts: unknown[];

beforeEach(() => {
  nav.erzeugt = [];
  nav.ladeErgebnis = true;
  nav.ladeSperre = null;
  nav.aktuell = undefined;
  nav.spruenge = [];
  pub.fehler = null;
  puts = [];
  const stand: Fortschritt = {
    buchId: 'e1', anteil: 0.43, locator: JSON.stringify(fixture), fertig: false, aktualisiert: 1, sekunden: null,
  };
  fortschritt = () => new Response(JSON.stringify(stand), { status: 200, headers: { 'Content-Type': 'application/json' } });
  vi.stubGlobal('matchMedia', (q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} }));
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      if (methode === 'GET' && pfad === '/api/buch/e1/fortschritt') return fortschritt();
      if (methode === 'PUT' && pfad === '/api/buch/e1/fortschritt') {
        puts.push(JSON.parse(init.body as string));
        return new Response(null, { status: 204 });
      }
      return new Response(null, { status: 404 });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  sessionStorage.clear();
});

/** Navigator erzeugt und `load` abgeschlossen. */
async function geladen() {
  await waitFor(() => expect(nav.erzeugt).toHaveLength(1));
  await new Promise((r) => setTimeout(r, 10));
}

/** Speicherer sofort schreiben lassen (wie beim Verlassen der Seite). */
async function verlassen() {
  window.dispatchEvent(new Event('pagehide'));
  await new Promise((r) => setTimeout(r, 0));
}

describe('EpubLeser', () => {
  it('startetAmServerStandUndSpeichertImAppFormat', async () => {
    render(EpubLeser, { id: 'e1', titel: 'Die Verwandlung' });
    await geladen();
    expect((nav.erzeugt[0].start as Locator).serialize()).toMatchObject({ href: KAPITEL, text: fixture.text });
    nav.erzeugt[0].zuhoerer.positionChanged(locator(0.5));
    await verlassen();
    await waitFor(() => expect(puts).toHaveLength(1));
    const put = puts[0] as { anteil: number; locator: string; fertig: unknown };
    expect(put.anteil).toBe(0.5);
    expect(put.fertig).toBeNull();
    expect(JSON.parse(put.locator)).toEqual({
      href: KAPITEL,
      type: 'application/xhtml+xml',
      locations: { progression: 0.1, position: 4, totalProgression: 0.5 },
    });
    // Mit dem ersten Blättern geht die Leiste weg.
    expect(screen.queryByRole('button', { name: 'Darstellung' })).toBeNull();
  });

  it('leisteMitProzentBeimOeffnen', async () => {
    nav.aktuell = locator(0.43);
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    expect(screen.getByText('43 %')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Zurück' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Darstellung' })).toBeTruthy();
  });

  it('textstelleWeitWegVonProgressionGiltNicht', async () => {
    // Readium hat den Text anderswo im Kapitel gefunden (progression 0.1 statt 0.5).
    nav.aktuell = locator(0.05);
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    expect(nav.spruenge).toHaveLength(1);
    const ziel = (nav.spruenge[0] as Locator).serialize() as Record<string, unknown>;
    expect(ziel.text).toBeUndefined();
    expect(ziel.locations).toMatchObject({ progression: 0.5, position: 26 });
  });

  it('textstelleNahBleibt', async () => {
    nav.aktuell = L.deserialize({ href: KAPITEL, type: 'application/xhtml+xml', locations: { progression: 0.48, totalProgression: 0.43 } });
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    expect(nav.spruenge).toHaveLength(0);
  });

  it('meldetNichtsVorDemStartsprung', async () => {
    let frei!: () => void;
    nav.ladeSperre = new Promise((r) => (frei = r));
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await waitFor(() => expect(nav.erzeugt).toHaveLength(1));
    nav.erzeugt[0].zuhoerer.positionChanged(locator(0.01));
    frei();
    await verlassen();
    expect(puts).toHaveLength(0);
  });

  it('startstelleNochmalsGemeldetKeinSpeichern', async () => {
    nav.aktuell = locator(0.43);
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    // Readium meldet die Startstelle nach dem Sprung nochmals: keine Bewegung.
    nav.erzeugt[0].zuhoerer.positionChanged(locator(0.43));
    await verlassen();
    expect(puts).toHaveLength(0);
    // Danach zählt jede Bewegung, auch zurück an dieselbe Stelle.
    const weiter = L.deserialize({ href: KAPITEL, type: 'application/xhtml+xml', locations: { progression: 0.2, position: 5, totalProgression: 0.45 } })!;
    nav.erzeugt[0].zuhoerer.positionChanged(weiter);
    nav.erzeugt[0].zuhoerer.positionChanged(locator(0.43));
    await verlassen();
    expect(puts).toHaveLength(1);
    expect((puts[0] as { anteil: number }).anteil).toBe(0.43);
  });

  it('ohneTotalProgressionKeinSpeichern', async () => {
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    nav.erzeugt[0].zuhoerer.positionChanged(locator());
    await verlassen();
    expect(puts).toHaveLength(0);
  });

  it('standNichtLadbarKeinLeserKeinSpeichern', async () => {
    fortschritt = () => new Response(null, { status: 500 });
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await waitFor(() => expect(screen.getByText('Lesestand konnte nicht geladen werden')).toBeTruthy());
    expect(screen.getByRole('button', { name: 'Nochmals' })).toBeTruthy();
    expect(nav.erzeugt).toHaveLength(0);
    await verlassen();
    expect(puts).toHaveLength(0);
  });

  it('ohneStandStartetAmAnfang', async () => {
    fortschritt = () => new Response(null, { status: 204 });
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await waitFor(() => expect(nav.erzeugt).toHaveLength(1));
    expect(nav.erzeugt[0].start).toBeUndefined();
  });

  it('publikation503NochmalsMoeglich', async () => {
    pub.fehler = 503;
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await waitFor(() => expect(screen.getByText('Buch lässt sich im Web gerade nicht öffnen')).toBeTruthy());
    expect(screen.getByRole('button', { name: 'Nochmals' })).toBeTruthy();
  });

  it('kapitelLaedtNichtImWebNichtLesbar', async () => {
    nav.ladeErgebnis = false;
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await waitFor(() =>
      expect(screen.getByText('Dieses Buch lässt sich im Web nicht öffnen – in der App lesen')).toBeTruthy(),
    );
    expect(screen.queryByRole('button', { name: 'Nochmals' })).toBeNull();
  });

  it('handleLocatorNurAussenlinks', async () => {
    // C13: interne Links bleiben bei Readium; ein Ladefehler soll sich zeigen, nicht verschluckt werden.
    const oeffnen = vi.fn();
    vi.stubGlobal('open', oeffnen);
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    const handle = (nav.erzeugt[0].zuhoerer as unknown as { handleLocator: (l: Locator) => boolean }).handleLocator;
    const aussen = L.deserialize({ href: 'https://example.org/a', type: 'text/html', locations: {} }) as Locator;
    expect(handle(aussen)).toBe(true);
    expect(oeffnen).toHaveBeenCalledWith('https://example.org/a', '_blank', 'noopener,noreferrer');
    const innen = L.deserialize({ href: 'OEBPS/kapitel2.xhtml', type: 'application/xhtml+xml', locations: {} }) as Locator;
    expect(handle(innen)).toBe(false);
    const fremd = L.deserialize({ href: 'javascript:alert(1)', type: 'text/html', locations: {} }) as Locator;
    expect(handle(fremd)).toBe(false);
    expect(oeffnen).toHaveBeenCalledTimes(1);
  });

  it('linksAufLiberSelbstWerdenIgnoriert', async () => {
    // M2: ein absoluter Link auf den eigenen Ursprung wäre eine Navigation mit Sitzungscookie.
    const oeffnen = vi.fn();
    vi.stubGlobal('open', oeffnen);
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    const handle = (nav.erzeugt[0].zuhoerer as unknown as { handleLocator: (l: Locator) => boolean }).handleLocator;
    for (const href of [`${location.origin}/api/abmelden`, `${location.origin.toUpperCase()}/start`]) {
      const eigen = L.deserialize({ href, type: 'text/html', locations: {} }) as Locator;
      expect(handle(eigen)).toBe(true);
    }
    expect(oeffnen).not.toHaveBeenCalled();
  });

  it('blaetternLaesstPlatzFuerDieLeiste', async () => {
    // Paginiert überdeckt die Leiste sonst die erste Zeile; die Bühne beginnt unter ihr.
    render(EpubLeser, { id: 'e1', titel: 'T' });
    await geladen();
    expect(screen.getByTestId('buehne').classList.contains('blaettern')).toBe(true);
    const buehne = cssRegel(leserQuelle, '.buehne.blaettern');
    expect(buehne['top']).toBe('var(--oben)');
    expect(buehne['bottom']).toBe('var(--unten)');
    expect(cssRegel(leserQuelle, '.oben')['min-height']).toBe('var(--oben)');
    expect(cssRegel(leserQuelle, '.unten')['min-height']).toBe('var(--unten)');
  });
});

