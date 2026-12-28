<script lang="ts">
  // PDF-Leser mit PDF.js, Gegenstück zum Kotlin-PDF-Navigator der App. Die Seiten stehen untereinander
  // und werden fortlaufend gescrollt. Gespeichert wird ein Readium-Locator wie in der App (pdfLocator.ts),
  // dazu der Anteil, wie weit die Seite oben aus dem Bild gescrollt ist.
  import { onDestroy, tick } from 'svelte';
  import 'pdfjs-dist/web/pdf_viewer.css';
  import workerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url';
  import type { PDFDocumentLoadingTask, PDFDocumentProxy } from 'pdfjs-dist';
  import type { EventBus, PDFViewer } from 'pdfjs-dist/web/pdf_viewer.mjs';
  import Laden from '../../lib/ui/Laden.svelte';
  import Symbol from '../../lib/ui/Symbol.svelte';
  import { api } from '../../lib/api/api';
  import { zurueckOder } from '../../lib/router';
  import { Speicherer } from '../speicherer';
  import { pdfSetzen, pdfStart } from './pdfLocator';

  let { id, titel }: { id: string; titel: string } = $props();

  const ZOOM_MIN = 0.25;
  const ZOOM_MAX = 5;
  const ZOOM_SCHRITT = 1.2;
  /** So wenig darf sich der Seitenanteil nach dem Startsprung ändern, ohne dass es als Bewegung zählt. */
  const RUHE_ANTEIL = 0.01;
  /** Feste Daten von PDF.js; der Build kopiert sie nach dist/pdfjs/ (vite.config.ts). */
  const PDFJS = `${import.meta.env.BASE_URL}pdfjs/`;

  const OHNE_STAND = 'Lesestand konnte nicht geladen werden';
  const NICHT_GELADEN = 'PDF konnte nicht geladen werden';

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; seiten: number };
  let zustand = $state<Zustand>({ art: 'laedt' });
  let seite = $state(1);
  let breite = $state(true);

  let behaelter: HTMLDivElement | undefined = $state();
  let ladeAufgabe: PDFDocumentLoadingTask | null = null;
  let viewer: PDFViewer | null = null;
  let bus: EventBus | null = null;
  /** Beendet die Listener des Viewers (Scroll, Resize, Textauswahl) beim Abbau. */
  let viewerAbbruch: AbortController | null = null;
  /** Seit dem Startsprung bedient (Rad, Zeiger, Taste)? Vorher ist ein Rutschen auf der Startseite Layout. */
  let bedient = false;
  let speicherer: Speicherer | null = null;
  /** Href des gespeicherten Locators; bleibt beim Speichern erhalten. */
  let href: string | null = null;
  /** Stelle nach dem Startsprung; erst eine Bewegung von dort wird gemeldet (C10). */
  let ruhe: { seite: number; anteil: number } | null = null;
  let bereit = false;
  let auftrag = 0;

  async function laden() {
    const nr = ++auftrag;
    await abbauen();
    zustand = { art: 'laedt' };

    // C15: Lässt sich der Stand nicht laden, wird nicht gelesen (sonst überschreibt Seite 1 ihn).
    const standAuftrag = api.fortschritt(id).then(
      (s) => ({ ok: true as const, s }),
      () => ({ ok: false as const }),
    );

    let pdfjs: typeof import('pdfjs-dist');
    let ansicht: typeof import('pdfjs-dist/web/pdf_viewer.mjs');
    let dok: PDFDocumentProxy;
    try {
      pdfjs = await import('pdfjs-dist');
      // pdf_viewer.mjs liest PDF.js beim Laden aus globalThis.pdfjsLib.
      (globalThis as { pdfjsLib?: unknown }).pdfjsLib = pdfjs;
      ansicht = await import('pdfjs-dist/web/pdf_viewer.mjs');
      pdfjs.GlobalWorkerOptions.workerSrc = workerUrl;
      const aufgabe = pdfjs.getDocument({
        url: api.dateiUrl(id),
        cMapUrl: `${PDFJS}cmaps/`,
        cMapPacked: true,
        standardFontDataUrl: `${PDFJS}standard_fonts/`,
        wasmUrl: `${PDFJS}wasm/`,
        iccUrl: `${PDFJS}iccs/`,
        enableXfa: false,
      });
      if (nr !== auftrag) return void aufgabe.destroy().catch(() => {});
      ladeAufgabe = aufgabe;
      dok = await aufgabe.promise;
    } catch {
      // Die Meldungen von PDF.js sind englisch; angezeigt wird nur, dass es nicht ging.
      if (nr === auftrag) zustand = { art: 'fehler', text: NICHT_GELADEN };
      return;
    }
    // Neuer Auftrag: dessen abbauen() hat die Ladeaufgabe (samt Dokument und Worker) schon beendet.
    if (nr !== auftrag) return;

    const stand = await standAuftrag;
    if (nr !== auftrag) return;
    if (!stand.ok) {
      zustand = { art: 'fehler', text: OHNE_STAND };
      return;
    }

    const seiten = dok.numPages;
    const start = pdfStart(stand.s?.locator ?? null, seiten);
    href = start.href;
    seite = start.seite;
    zustand = { art: 'fertig', seiten };
    await tick();
    if (nr !== auftrag || !behaelter) return;

    const eventBus = new ansicht.EventBus();
    const links = new ansicht.PDFLinkService({
      eventBus,
      externalLinkTarget: ansicht.LinkTarget.BLANK,
      externalLinkRel: 'noopener noreferrer nofollow',
    });
    // Ohne scriptingManager bleibt enableScripting des Viewers false: kein JavaScript aus dem PDF.
    viewerAbbruch = new AbortController();
    // `abortSignal` liest der PDFViewer (pdf_viewer.mjs), die Typen von pdfjs-dist führen es nicht.
    const optionen: ConstructorParameters<typeof ansicht.PDFViewer>[0] & { abortSignal: AbortSignal } = {
      container: behaelter,
      eventBus,
      abortSignal: viewerAbbruch.signal,
      linkService: links,
      annotationMode: pdfjs.AnnotationMode.ENABLE,
      removePageBorders: false,
    };
    const v = new ansicht.PDFViewer(optionen);
    links.setViewer(v);
    bus = eventBus;
    viewer = v;

    eventBus.on('pagesinit', () => {
      if (nr !== auftrag) return;
      v.currentScaleValue = 'page-width';
      v.scrollPageIntoView({ pageNumber: start.seite });
      // Genau auf die Stelle: Seitenoberkante an den Rand, dann um den Seitenanteil weiter (wie seitenAnteil()).
      const div = v.getPageView(start.seite - 1)?.div as HTMLElement | undefined;
      if (div && behaelter) {
        const r = div.getBoundingClientRect();
        behaelter.scrollTop += r.top - behaelter.getBoundingClientRect().top + start.seitenAnteil * r.height;
      }
      ruhe = { seite: start.seite, anteil: start.seitenAnteil };
      bedient = false;
      speicherer = new Speicherer(id, stand.s ? { start: stand.s } : {});
      bereit = true;
    });
    eventBus.on('pagechanging', ({ pageNumber }: { pageNumber: number }) => {
      seite = pageNumber;
      melden();
    });
    eventBus.on('updateviewarea', () => melden());

    v.setDocument(dok);
    links.setDocument(dok);
  }

  /** Wie weit die aktuelle Seite oben aus dem Bild gescrollt ist (0 = Seitenanfang oben, 1 = Seitenende). */
  function seitenAnteil(n: number): number {
    const div = viewer?.getPageView(n - 1)?.div as HTMLElement | undefined;
    if (!div || !behaelter) return 0;
    const r = div.getBoundingClientRect();
    if (r.height <= 0) return 0;
    const a = (behaelter.getBoundingClientRect().top - r.top) / r.height;
    return Math.min(1, Math.max(0, a));
  }

  function melden() {
    if (!bereit || !viewer || !speicherer || zustand.art !== 'fertig') return;
    const n = viewer.currentPageNumber;
    const anteil = seitenAnteil(n);
    if (ruhe) {
      // Auf der Startseite: ohne Bedienung ist eine Verschiebung Layout-Drift (gemischte Seitengrössen
      // werden erst nach und nach gemessen), keine Bewegung. Nicht schreiben.
      if (n === ruhe.seite && (!bedient || Math.abs(anteil - ruhe.anteil) < RUHE_ANTEIL)) return;
      ruhe = null;
    }
    seite = n;
    speicherer.melden(pdfSetzen(n, zustand.seiten, anteil, href ?? undefined));
  }

  async function abbauen() {
    bereit = false;
    ruhe = null;
    void speicherer?.beenden();
    speicherer = null;
    viewer?.setDocument(null as unknown as PDFDocumentProxy);
    viewer = null;
    viewerAbbruch?.abort();
    viewerAbbruch = null;
    bus = null;
    const aufgabe = ladeAufgabe;
    ladeAufgabe = null;
    await aufgabe?.destroy().catch(() => {});
  }

  $effect(() => {
    void id;
    void laden();
  });

  onDestroy(() => {
    auftrag++;
    void abbauen();
  });

  function zoomen(faktor: number) {
    if (!viewer) return;
    breite = false;
    viewer.currentScale = Math.min(ZOOM_MAX, Math.max(ZOOM_MIN, viewer.currentScale * faktor));
  }

  function aufBreite() {
    if (!viewer) return;
    breite = true;
    viewer.currentScaleValue = 'page-width';
  }

  /** Bei «Breite» folgt die Seite der Fenstergrösse. */
  function groesseGeaendert() {
    if (breite && viewer && bus) viewer.currentScaleValue = 'page-width';
  }

  const bedienung = () => (bedient = true);

  /** C14: ohne vorherigen Eintrag der App (direkt geöffnete Adresse) zur Detailseite. */
  const zurueck = () => zurueckOder({ seite: 'buch', id });
</script>

<svelte:window onresize={groesseGeaendert} />

<div class="leser">
  <header class="leiste">
    <button type="button" class="symbolknopf" aria-label="Zurück" onclick={zurueck}>
      <Symbol name="arrow_back" />
    </button>
    <span class="titel">{titel}</span>
    {#if zustand.art === 'fertig'}
      <span class="seitenangabe">Seite {seite} von {zustand.seiten}</span>
      <div class="zoom" role="group" aria-label="Zoom">
        <button type="button" class="knopf" aria-label="Verkleinern" onclick={() => zoomen(1 / ZOOM_SCHRITT)}>−</button>
        <button type="button" class="knopf" aria-label="Vergrössern" onclick={() => zoomen(ZOOM_SCHRITT)}>+</button>
        <button type="button" class={['knopf', { an: breite }]} aria-pressed={breite} onclick={aufBreite}>Breite</button>
      </div>
    {/if}
  </header>
  {#if zustand.art === 'laedt'}
    <Laden />
  {:else if zustand.art === 'fehler'}
    <Laden fehler={zustand.text} nochmals={laden} />
  {:else}
    <div class="flaeche">
      <!-- PDF.js verlangt einen absolut positionierten Behälter mit dem Viewer darin. -->
      <div
        class="behaelter"
        data-testid="behaelter"
        bind:this={behaelter}
        tabindex="-1"
        role="presentation"
        onwheel={bedienung}
        onpointerdown={bedienung}
        ontouchstart={bedienung}
        onkeydown={bedienung}
      >
        <div class="pdfViewer"></div>
      </div>
    </div>
  {/if}
</div>

<style>
  .leser {
    position: fixed;
    inset: 0;
    display: flex;
    flex-direction: column;
    background: var(--surface);
    color: var(--on-surface);
  }
  .leiste {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.25rem 1rem;
    padding-top: max(0.25rem, env(safe-area-inset-top));
  }
  .titel {
    flex: 1;
    min-width: 0;
    font-size: 1.1rem;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .seitenangabe {
    font-size: 0.9rem;
    font-weight: 500;
    white-space: nowrap;
  }
  .zoom {
    display: flex;
    gap: 0.25rem;
  }
  .zoom .knopf {
    min-width: 2.5rem;
    /* Schmaler als .knopf, sonst passt die Leiste bei 390 px nicht. */
    padding: 0 0.75rem;
  }
  .zoom .an {
    background: var(--primary);
    color: var(--on-primary);
  }
  .flaeche {
    position: relative;
    flex: 1;
  }
  .behaelter {
    position: absolute;
    inset: 0;
    overflow: auto;
    background: var(--surface-container, #888);
    outline: none;
  }
  .symbolknopf {
    display: inline-flex;
    padding: 0.5rem;
    border: 0;
    border-radius: 50%;
    background: none;
    color: inherit;
    cursor: pointer;
  }
</style>
