import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import type { Fortschritt } from '../../lib/api/modelle';
import pdfLeserQuelle from './PdfLeser.svelte?raw';
import { cssRegel } from '../../../test/cssRegel';

// PDF.js wird ersetzt: getDocument merkt sich die Parameter, der Viewer seine Optionen und Sprünge.
const pdf = vi.hoisted(() => ({
  parameter: [] as Record<string, unknown>[],
  viewerOptionen: [] as Record<string, unknown>[],
  spruenge: [] as unknown[],
  bus: null as { dispatch: (name: string, daten?: unknown) => void } | null,
  viewer: null as { currentPageNumber: number } | null,
  seiten: 10,
  globalBeimLaden: undefined as unknown,
  linkOptionen: [] as Record<string, unknown>[],
  /** Lage der Seite (getBoundingClientRect) für seitenAnteil(); null = leeres div. */
  seitenLage: null as { top: number; height: number } | null,
}));

vi.mock('pdfjs-dist', () => ({
  GlobalWorkerOptions: { workerSrc: '' },
  AnnotationMode: { DISABLE: 0, ENABLE: 1, ENABLE_FORMS: 2, ENABLE_STORAGE: 3 },
  getDocument: (p: Record<string, unknown>) => {
    pdf.parameter.push(p);
    const dok = { numPages: pdf.seiten, destroy: async () => {} };
    return { promise: Promise.resolve(dok), destroy: async () => {} };
  },
}));

vi.mock('pdfjs-dist/web/pdf_viewer.mjs', () => {
  // Wie das echte pdf_viewer.mjs: liest PDF.js beim Laden aus globalThis.pdfjsLib.
  pdf.globalBeimLaden = (globalThis as { pdfjsLib?: unknown }).pdfjsLib;
  class EventBus {
    private h = new Map<string, ((d: unknown) => void)[]>();
    on(name: string, f: (d: unknown) => void) {
      this.h.set(name, [...(this.h.get(name) ?? []), f]);
    }
    dispatch(name: string, daten: unknown = {}) {
      for (const f of this.h.get(name) ?? []) f(daten);
    }
  }
  return {
    EventBus,
    LinkTarget: { NONE: 0, SELF: 1, BLANK: 2 },
    PDFLinkService: class {
      constructor(o: Record<string, unknown>) {
        pdf.linkOptionen.push(o);
      }
      setViewer() {}
      setDocument() {}
    },
    PDFViewer: class {
      currentPageNumber = 1;
      currentScale = 1;
      currentScaleValue = 'auto';
      private bus: EventBus;
      constructor(o: Record<string, unknown>) {
        pdf.viewerOptionen.push(o);
        this.bus = o.eventBus as EventBus;
        pdf.bus = this.bus;
        pdf.viewer = this;
      }
      setDocument(d: unknown) {
        if (d) queueMicrotask(() => this.bus.dispatch('pagesinit'));
      }
      scrollPageIntoView(p: { pageNumber: number }) {
        pdf.spruenge.push(p);
        this.currentPageNumber = p.pageNumber;
      }
      getPageView() {
        const div = document.createElement('div');
        const lage = pdf.seitenLage;
        if (lage) div.getBoundingClientRect = () => ({ top: lage.top, height: lage.height }) as DOMRect;
        return { div };
      }
    },
  };
});

const { default: PdfLeser } = await import('./PdfLeser.svelte');

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const KOTLIN_SEITE_7 =
  '{"href":"publication.pdf","type":"application/pdf","locations":{"fragments":["page=7"],"progression":0.6,"position":7,"totalProgression":0.6}}';

function stand(locator: string): Fortschritt {
  return { buchId: 'p1', anteil: 0.6, locator, fertig: false, aktualisiert: 1, sekunden: null };
}

let fortschritt: () => Response;
let puts: string[];

beforeEach(() => {
  pdf.parameter = [];
  pdf.viewerOptionen = [];
  pdf.spruenge = [];
  pdf.seiten = 10;
  pdf.linkOptionen = [];
  pdf.seitenLage = null;
  fortschritt = () => json(200, stand(KOTLIN_SEITE_7));
  puts = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (pfad: string, init: RequestInit = {}) => {
      const methode = init.method ?? 'GET';
      if (methode === 'GET' && pfad === '/api/buch/p1/fortschritt') return fortschritt();
      if (methode === 'PUT' && pfad === '/api/buch/p1/fortschritt') {
        puts.push(init.body as string);
        return new Response(null, { status: 204 });
      }
      return json(404, { meldung: 'unbekannt' });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('PdfLeser', () => {
  it('keinScripting', async () => {
    render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    await waitFor(() => expect(pdf.viewerOptionen).toHaveLength(1));
    // Ohne scriptingManager setzt PDF.js enableScripting des Viewers auf false.
    expect(pdf.viewerOptionen[0].scriptingManager).toBeUndefined();
    expect(pdf.parameter[0].enableScripting).not.toBe(true);
    expect(pdf.parameter[0]).toMatchObject({
      url: '/api/buch/p1/datei',
      cMapUrl: '/pdfjs/cmaps/',
      standardFontDataUrl: '/pdfjs/standard_fonts/',
      wasmUrl: '/pdfjs/wasm/',
      iccUrl: '/pdfjs/iccs/',
      enableXfa: false,
    });
    // pdf_viewer.mjs fand PDF.js beim Laden schon in globalThis.pdfjsLib.
    expect(pdf.globalBeimLaden).toBeTruthy();
    const { GlobalWorkerOptions } = await import('pdfjs-dist');
    expect(GlobalWorkerOptions.workerSrc).toMatch(/pdf\.worker\.min\.mjs/);
  });

  it('startSeiteAusLocator', async () => {
    render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    await waitFor(() => expect(pdf.spruenge).toEqual([{ pageNumber: 7 }]));
    expect(await screen.findByText('Seite 7 von 10')).toBeTruthy();
    // Der Startsprung allein speichert nichts (C10).
    pdf.bus!.dispatch('updateviewarea');
    await new Promise((r) => setTimeout(r, 2100));
    expect(puts).toEqual([]);
  });

  it('blaetternSpeichertLocatorWieKotlin', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    await waitFor(() => expect(pdf.spruenge).toHaveLength(1));
    pdf.viewer!.currentPageNumber = 10;
    pdf.bus!.dispatch('pagechanging', { pageNumber: 10 });
    await vi.advanceTimersByTimeAsync(2100);
    expect(puts).toHaveLength(1);
    const body = JSON.parse(puts[0]);
    expect(body.anteil).toBe(0.9);
    expect(body.fertig).toBe(true);
    expect(JSON.parse(body.locator)).toStrictEqual({
      href: 'publication.pdf',
      type: 'application/pdf',
      locations: { liberSeitenAnteil: 0, fragments: ['page=10'], progression: 0.9, position: 10, totalProgression: 0.9 },
    });
  });

  it('standNichtLadbarLiestNicht', async () => {
    // C15: ohne Server-Stand kein Leser, sonst überschreibt Seite 1 den echten Stand.
    fortschritt = () => json(500, { meldung: 'kaputt' });
    render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    expect(await screen.findByText('Lesestand konnte nicht geladen werden')).toBeTruthy();
    expect(pdf.viewerOptionen).toHaveLength(0);
    expect(screen.getByRole('button', { name: 'Nochmals' })).toBeTruthy();
  });

  it('ohneStandSeiteEins', async () => {
    fortschritt = () => new Response(null, { status: 204 });
    render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    await waitFor(() => expect(pdf.spruenge).toEqual([{ pageNumber: 1 }]));
  });
});

describe('PdfLeser Leiste', () => {
  it('zoomKnoepfeSchmal', () => {
    // Bei 390 px lief die Leiste 7 px über, «Breite» war abgeschnitten: die Knöpfe hatten das
    // breite Polster von .knopf (1,5rem je Seite).
    expect(cssRegel(pdfLeserQuelle, '.zoom .knopf')['padding']).toBe('0 0.75rem');
  });

  it('linksNachAussenInNeuemTabOhneOpener', async () => {
    render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    await waitFor(() => expect(pdf.linkOptionen).toHaveLength(1));
    expect(pdf.linkOptionen[0]).toMatchObject({ externalLinkTarget: 2, externalLinkRel: 'noopener noreferrer nofollow' });
  });

  it('viewerHoertBeimAbbauAuf', async () => {
    // abortSignal entfernt die Listener des Viewers (Scroll, Resize, Textauswahl) beim Verlassen.
    const { unmount } = render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    await waitFor(() => expect(pdf.viewerOptionen).toHaveLength(1));
    const signal = pdf.viewerOptionen[0].abortSignal as AbortSignal;
    expect(signal).toBeInstanceOf(AbortSignal);
    expect(signal.aborted).toBe(false);
    unmount();
    expect(signal.aborted).toBe(true);
  });

  it('driftAufDerStartseiteSchreibtNicht', async () => {
    // Gemischte Seitengrössen: PDF.js setzt die echten Masse erst nach und nach, die Startseite
    // rutscht ohne Zutun. Auf derselben Seite zählt das erst nach einer Bedienung als Bewegung.
    vi.useFakeTimers({ shouldAdvanceTime: true });
    render(PdfLeser, { id: 'p1', titel: 'Die Verwandlung' });
    await waitFor(() => expect(pdf.spruenge).toHaveLength(1));
    pdf.viewer!.currentPageNumber = 7;
    pdf.seitenLage = { top: -400, height: 1000 };
    pdf.bus!.dispatch('updateviewarea');
    await vi.advanceTimersByTimeAsync(2100);
    expect(puts).toEqual([]);
    await fireEvent.wheel(screen.getByTestId('behaelter'), { deltaY: 100 });
    pdf.bus!.dispatch('updateviewarea');
    await vi.advanceTimersByTimeAsync(2100);
    expect(puts).toHaveLength(1);
    expect(JSON.parse(JSON.parse(puts[0]).locator).locations.liberSeitenAnteil).toBe(0.4);
  });
});

