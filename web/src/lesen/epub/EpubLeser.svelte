<script lang="ts">
  // EPUB-Leser mit dem Readium-TS-Navigator, Gegenstück zu ReadiumReaderScreen.kt der App. Die
  // Position geht als Readium-Locator mit Textstelle zum Server, damit App und Web dieselbe Stelle
  // finden. Blättern mit ←/→ und Klick auf die Ränder (Readium), Klick in die Mitte zeigt die Leiste.
  import { onDestroy, tick } from 'svelte';
  import { EpubNavigator, EpubPreferences, type EpubNavigatorListeners } from '@readium/navigator';
  import type { Link, Locator, Publication } from '@readium/shared';
  import Laden from '../../lib/ui/Laden.svelte';
  import Symbol from '../../lib/ui/Symbol.svelte';
  import Blatt from '../../lib/ui/Blatt.svelte';
  import { api } from '../../lib/api/api';
  import type { Fortschritt } from '../../lib/api/modelle';
  import { zurueckOder } from '../../lib/router';
  import { epubSetzen } from '../fortschritt';
  import { Speicherer } from '../speicherer';
  import { PublikationFehler, mitTextstelle, nahAmStart, ohneText, publikationLaden, startLocator } from './readium';
  import { textstelle } from './textstelle';
  import {
    MAX,
    MIN,
    THEMEN,
    alsPreferences,
    groesser,
    kleiner,
    ladeEinstellungen,
    speichereEinstellungen,
    type LeseEinstellungen,
  } from './leseEinstellungen';

  let { id, titel }: { id: string; titel: string } = $props();

  const NICHT_JETZT = 'Buch lässt sich im Web gerade nicht öffnen';
  const NIE = 'Dieses Buch lässt sich im Web nicht öffnen – in der App lesen';
  const OHNE_STAND = 'Lesestand konnte nicht geladen werden';

  type Zustand =
    | { art: 'laedt' }
    | { art: 'fehler'; text: string; nochmals: boolean }
    | { art: 'fertig'; publikation: Publication };
  let zustand = $state<Zustand>({ art: 'laedt' });
  let leiste = $state(true);
  let inhaltOffen = $state(false);
  let darstellungOffen = $state(false);
  let einstellungen = $state<LeseEinstellungen>(ladeEinstellungen());
  let anteil = $state<number | null>(null);

  let buehne: HTMLElement | undefined = $state();
  let navigator: EpubNavigator | null = null;
  let speicherer: Speicherer | null = null;
  /** Erst nach dem Sprung an die Startstelle melden (C10). */
  let bereit = false;
  /**
   * Stelle nach dem Startsprung. Readium meldet sie danach oft nochmals; das ist keine Bewegung und
   * wird nicht gespeichert, sonst ersetzte schon das blosse Öffnen den Locator der App durch die
   * oberste Zeile der Web-Seite (und die Stelle wanderte bei jedem Wechsel ein Stück zurück).
   */
  let ruhe: { href: string; progression: number | undefined } | null = null;
  let auftrag = 0;

  async function laden() {
    const nr = ++auftrag;
    await abbauen();
    zustand = { art: 'laedt' };
    anteil = null;

    // C15: Lässt sich der Stand nicht laden, wird nicht gelesen (sonst überschreibt der Leser ihn).
    const standAuftrag = api.fortschritt(id).then(
      (s) => ({ ok: true as const, s }),
      () => ({ ok: false as const }),
    );
    let publikation: Publication;
    try {
      publikation = await publikationLaden(api.pubManifestUrl(id));
    } catch (e) {
      if (nr !== auftrag) return;
      // 404 heisst: der Server kann dieses Buch nicht als Web-Publikation liefern.
      const nie = e instanceof PublikationFehler && e.status === 404;
      zustand = { art: 'fehler', text: nie ? NIE : NICHT_JETZT, nochmals: !nie };
      return;
    }
    const stand = await standAuftrag;
    if (nr !== auftrag) return;
    if (!stand.ok) {
      zustand = { art: 'fehler', text: OHNE_STAND, nochmals: true };
      return;
    }

    let positionen: Locator[];
    try {
      positionen = await publikation.positionsFromManifest();
    } catch {
      if (nr === auftrag) zustand = { art: 'fehler', text: NICHT_JETZT, nochmals: true };
      return;
    }
    if (nr !== auftrag) return;

    zustand = { art: 'fertig', publikation };
    await tick();
    if (nr !== auftrag || !buehne) return;

    const start = startLocator(stand.s?.locator ?? null);
    const nav = new EpubNavigator(buehne, publikation, zuhoerer(), positionen, start, {
      preferences: alsPreferences(einstellungen),
      defaults: {},
      keyboardPeripherals: [
        { type: 'zurueck', keyCombos: [{ keyCode: 37, suppressOnInteractiveElement: true }, { keyCode: 33 }] },
        { type: 'weiter', keyCombos: [{ keyCode: 39, suppressOnInteractiveElement: true }, { keyCode: 34 }] },
      ],
    });
    navigator = nav;
    let ok = false;
    try {
      ok = (await nav.load()) !== false;
      // C16: Readium sucht die Textstelle im ganzen Kapitel. Landet es weit weg von der gespeicherten
      // progression (gleicher Text anderswo), gilt die progression.
      if (ok && nr === auftrag && start?.text?.highlight && !nahAmStart(start, nav.currentLocator, positionen)) {
        ok = await new Promise<boolean>((fertig) => nav.go(ohneText(start), false, fertig));
      }
    } catch {
      ok = false;
    }
    if (nr !== auftrag) return;
    if (!ok) {
      // C13: Kapitel lädt nicht (z. B. «#» im Dateinamen, readium 0.11).
      await abbauen();
      zustand = { art: 'fehler', text: NIE, nochmals: false };
      return;
    }
    const jetzt = nav.currentLocator;
    anteil = jetzt?.locations.totalProgression ?? anteil;
    ruhe = jetzt ? { href: jetzt.href, progression: jetzt.locations.progression } : null;
    speicherer = new Speicherer(id, stand.s ? { start: stand.s } : {});
    bereit = true;
  }

  async function abbauen() {
    bereit = false;
    ruhe = null;
    const nav = navigator;
    navigator = null;
    void speicherer?.beenden();
    speicherer = null;
    await nav?.destroy().catch(() => {});
  }

  $effect(() => {
    void id;
    void laden();
  });

  onDestroy(() => {
    auftrag++;
    void abbauen();
  });

  /** Dokument des sichtbaren Kapitel-iframes (Readium hält ein zweites zum Vorladen verborgen). */
  function sichtbaresFenster(): Window | null {
    const frames = [...(buehne?.querySelectorAll('iframe') ?? [])];
    const f = frames.find((i) => getComputedStyle(i).visibility !== 'hidden' && i.contentDocument?.body);
    return f?.contentWindow ?? null;
  }

  function positionGewechselt(loc: Locator) {
    const gesamt = loc.locations?.totalProgression;
    if (gesamt !== undefined) anteil = gesamt;
    // Ohne Gesamtfortschritt nichts speichern (wie die App).
    if (!bereit || !speicherer || gesamt === undefined) return;
    if (ruhe && loc.href === ruhe.href && loc.locations.progression === ruhe.progression) return;
    ruhe = null;
    // Die Leiste steht beim Öffnen da und geht mit dem ersten Blättern weg (Mitte holt sie zurück).
    leiste = false;
    const fenster = sichtbaresFenster();
    // C1: im Scroll-Modus setzt go(text) die Stelle in die Mitte, also dort lesen; paginiert oben links.
    const punkt = einstellungen.scroll ? { x: 16, y: Math.round((fenster?.innerHeight ?? 0) / 2) } : { x: 16, y: 16 };
    const stelle = fenster ? textstelle(fenster.document, loc.href, punkt) : null;
    speicherer.melden(epubSetzen(JSON.stringify(mitTextstelle(loc, stelle)), gesamt));
  }

  function zuhoerer(): EpubNavigatorListeners {
    const nichts = () => {};
    return {
      frameLoaded: nichts,
      positionChanged: positionGewechselt,
      viewportChanged: nichts,
      timelineItemChanged: nichts,
      tap: () => false,
      click: () => false,
      zoom: nichts,
      // Klick bzw. Tippen in die Mitte.
      miscPointer: () => (leiste = !leiste),
      scroll: nichts,
      customEvent: nichts,
      handleLocator: (l: Locator) => {
        // Links nach aussen: in einem neuen Tab öffnen, ohne Zugriff auf Liber. Alles andere bleibt bei
        // Readium (false), damit ein Ladefehler sichtbar wird statt verschluckt (C13).
        if (!/^https?:\/\//i.test(l.href)) return false;
        // Links auf Liber selbst nie öffnen: das wäre eine Navigation mit dem Sitzungscookie (M2).
        let ziel: URL;
        try {
          ziel = new URL(l.href);
        } catch {
          return true;
        }
        if (ziel.origin === location.origin) return true;
        window.open(l.href, '_blank', 'noopener,noreferrer');
        return true;
      },
      textSelected: nichts,
      contentProtection: nichts,
      contextMenu: nichts,
      peripheral: (d) => {
        if (inhaltOffen || darstellungOffen) return;
        if (d.type === 'zurueck') navigator?.goLeft(false, nichts);
        else if (d.type === 'weiter') navigator?.goRight(false, nichts);
      },
    };
  }

  function einstellen(neu: LeseEinstellungen) {
    einstellungen = neu;
    speichereEinstellungen(neu);
    void navigator?.submitPreferences(new EpubPreferences(alsPreferences(neu)));
  }

  function zuKapitel(link: Link) {
    inhaltOffen = false;
    navigator?.goLink(link, false, () => {});
  }

  /** C14: ohne vorherigen Eintrag der App (direkt geöffnete Adresse) zur Detailseite. */
  const zurueck = () => zurueckOder({ seite: 'buch', id });

  const inhalt = $derived(zustand.art === 'fertig' ? (zustand.publikation.manifest.toc?.items ?? []) : []);
  const prozent = $derived(anteil === null ? null : Math.round(anteil * 100));
  const hintergrund = $derived(alsPreferences(einstellungen));
</script>

{#snippet kapitel(links: Link[])}
  <ul>
    {#each links as l, i (i)}
      <li>
        <button type="button" class="kapitel" onclick={() => zuKapitel(l)}>{l.title ?? l.href}</button>
        {#if l.children?.items.length}{@render kapitel(l.children.items)}{/if}
      </li>
    {/each}
  </ul>
{/snippet}

<div class="leser" style:background={hintergrund.backgroundColor} style:color={hintergrund.textColor}>
  {#if zustand.art === 'laedt'}
    <Laden />
  {:else if zustand.art === 'fehler'}
    <header class="leiste oben">
      <button type="button" class="symbolknopf" aria-label="Zurück" onclick={zurueck}>
        <Symbol name="arrow_back" />
      </button>
      <span class="titel">{titel}</span>
    </header>
    <Laden fehler={zustand.text} nochmals={zustand.nochmals ? laden : undefined} />
  {/if}
  {#if zustand.art === 'fertig'}
    <!-- Paginiert beginnt die Seite unter der Leiste (sonst verdeckt sie die erste Zeile); beim Scrollen
         liegt die Leiste über dem Text. Der Platz bleibt fest, damit das Ein-/Ausblenden nicht neu umbricht. -->
    <div class={['buehne', { blaettern: !einstellungen.scroll }]} data-testid="buehne" bind:this={buehne}></div>
    {#if leiste}
      <header class="leiste oben">
        <button type="button" class="symbolknopf" aria-label="Zurück" onclick={zurueck}>
          <Symbol name="arrow_back" />
        </button>
        <span class="titel">{titel}</span>
        {#if inhalt.length > 0}
          <button type="button" class="symbolknopf" aria-label="Inhaltsverzeichnis" onclick={() => (inhaltOffen = true)}>
            <Symbol name="list" />
          </button>
        {/if}
        <button type="button" class="symbolknopf aa" aria-label="Darstellung" onclick={() => (darstellungOffen = true)}>
          Aa
        </button>
      </header>
      {#if prozent !== null}
        <footer class="leiste unten"><span class="prozent">{prozent} %</span></footer>
      {/if}
    {/if}
  {/if}
</div>

<Blatt offen={inhaltOffen} titel="Inhalt" schliessen={() => (inhaltOffen = false)}>
  {#snippet kinder()}
    <nav class="inhalt" aria-label="Inhaltsverzeichnis">{@render kapitel(inhalt)}</nav>
  {/snippet}
</Blatt>

<Blatt offen={darstellungOffen} titel="Darstellung" schliessen={() => (darstellungOffen = false)}>
  {#snippet kinder()}
    <div class="darstellung">
      <div class="reihe">
        <button
          type="button"
          class="knopf"
          aria-label="Schrift kleiner"
          disabled={einstellungen.schriftgroesse <= MIN}
          onclick={() => einstellen(kleiner(einstellungen))}>A−</button
        >
        <span class="groesse">{Math.round(einstellungen.schriftgroesse * 100)} %</span>
        <button
          type="button"
          class="knopf"
          aria-label="Schrift grösser"
          disabled={einstellungen.schriftgroesse >= MAX}
          onclick={() => einstellen(groesser(einstellungen))}>A+</button
        >
      </div>
      <div class="reihe" role="group" aria-label="Thema">
        {#each THEMEN as t (t.wert)}
          <button
            type="button"
            class={['chip', { an: einstellungen.thema === t.wert }]}
            aria-pressed={einstellungen.thema === t.wert}
            onclick={() => einstellen({ ...einstellungen, thema: t.wert })}>{t.titel}</button
          >
        {/each}
      </div>
      <div class="reihe" role="group" aria-label="Lesart">
        <button
          type="button"
          class={['chip', { an: !einstellungen.scroll }]}
          aria-pressed={!einstellungen.scroll}
          onclick={() => einstellen({ ...einstellungen, scroll: false })}>Blättern</button
        >
        <button
          type="button"
          class={['chip', { an: einstellungen.scroll }]}
          aria-pressed={einstellungen.scroll}
          onclick={() => einstellen({ ...einstellungen, scroll: true })}>Scrollen</button
        >
      </div>
    </div>
  {/snippet}
</Blatt>

<style>
  .leser {
    /* Höhe der Leisten samt Rand des Geräts; die Bühne lässt paginiert genau so viel Platz. */
    --oben: calc(3.25rem + env(safe-area-inset-top, 0px));
    --unten: calc(2.25rem + env(safe-area-inset-bottom, 0px));
    position: fixed;
    inset: 0;
    overflow: hidden;
  }
  .buehne {
    position: absolute;
    inset: 0;
  }
  .buehne.blaettern {
    top: var(--oben);
    bottom: var(--unten);
  }
  /* C5: ohne diese Regel bleibt das Readium-iframe 300×150. */
  .buehne :global(.readium-navigator-iframe) {
    width: 100%;
    height: 100%;
    border: 0;
  }
  .leiste {
    position: absolute;
    left: 0;
    right: 0;
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.25rem 1rem;
    background: color-mix(in srgb, var(--surface) 92%, transparent);
    color: var(--on-surface);
    z-index: 1;
    box-sizing: border-box;
  }
  .oben {
    top: 0;
    min-height: var(--oben);
    padding-top: max(0.25rem, env(safe-area-inset-top));
  }
  .unten {
    bottom: 0;
    min-height: var(--unten);
    justify-content: center;
    padding-bottom: max(0.5rem, env(safe-area-inset-bottom));
  }
  .titel {
    flex: 1;
    font-size: 1.1rem;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .prozent {
    font-size: 0.9rem;
    font-weight: 500;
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
  .aa {
    font-size: 1.1rem;
    font-weight: 500;
    min-width: 2.5rem;
    justify-content: center;
  }
  .inhalt ul {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .inhalt ul :global(ul) {
    padding-left: 1rem;
  }
  .kapitel {
    display: block;
    width: 100%;
    padding: 0.6rem 0.25rem;
    border: 0;
    background: none;
    color: inherit;
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
  .kapitel:hover {
    background: var(--surface-container);
  }
  .darstellung {
    display: flex;
    flex-direction: column;
    gap: 1rem;
  }
  .reihe {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 0.75rem;
    flex-wrap: wrap;
  }
  .groesse {
    min-width: 4rem;
    text-align: center;
  }
  .chip {
    padding: 0.4rem 0.9rem;
    border: 1px solid var(--outline);
    border-radius: 0.5rem;
    background: none;
    color: inherit;
    font: inherit;
    cursor: pointer;
  }
  .chip.an {
    background: var(--primary-container);
    color: var(--on-primary-container);
    border-color: transparent;
  }
</style>
