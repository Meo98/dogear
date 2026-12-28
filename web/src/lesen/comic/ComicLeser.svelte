<script lang="ts">
  // Comic-Leser wie ComicReaderScreen.kt/ComicReaderViewModel.kt der App: quer Doppelseiten, hoch
  // Einzelseiten. Blättern mit ←/→, Antippen links/rechts oder Wischen; Antippen in der Mitte zeigt
  // die Leiste. Zoom per Doppelklick, Pinch oder Strg+Mausrad, bei Zoom lässt sich die Seite ziehen.
  import { onDestroy } from 'svelte';
  import { MediaQuery, SvelteSet } from 'svelte/reactivity';
  import Laden from '../../lib/ui/Laden.svelte';
  import Symbol from '../../lib/ui/Symbol.svelte';
  import { api } from '../../lib/api/api';
  import type { Fortschritt } from '../../lib/api/modelle';
  import { zurueckOder } from '../../lib/router';
  import { comicSetzen, seiteAusLocator } from '../fortschritt';
  import { Speicherer } from '../speicherer';
  import { doppelseiten, einzelseiten, gruppeVonSeite, neueSeite } from './doppelseiten';

  let { id, titel }: { id: string; titel: string } = $props();

  /** So viele Gruppen nach der sichtbaren werden vorgeladen (wie beyondViewportPageCount der App). */
  const VORAUS = 2;
  /** Wartezeit nach einem Klick, ob noch ein Doppelklick folgt. */
  const DOPPELKLICK_MS = 250;
  /** Ab dieser Strecke (px) ist eine Bewegung ein Wischen bzw. Ziehen, kein Antippen. */
  const WISCH_PX = 50;
  const TIPP_PX = 10;
  const ZOOM_MAX = 4;
  const ZOOM_DOPPELKLICK = 2.5;

  const quer = new MediaQuery('(orientation: landscape)');

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; anzahl: number };
  let zustand = $state<Zustand>({ art: 'laedt' });
  /** Zuletzt sichtbare Seite (0-basiert); sie bleibt beim Drehen erhalten. */
  let seite = $state(0);
  let leiste = $state(false);
  /** Wert des Reglers, solange er gezogen wird; sonst null (dann folgt er der Gruppe). */
  let reglerWert = $state<number | null>(null);
  /** Seiten, deren Bild nicht geladen werden konnte. */
  const kaputt = new SvelteSet<number>();
  let versuch = $state(0);

  let zoom = $state(1);
  let verschiebung = $state({ x: 0, y: 0 });

  let speicherer: Speicherer | null = null;
  let auftrag = 0;
  let buehne: HTMLElement | undefined = $state();

  const anzahl = $derived(zustand.art === 'fertig' ? zustand.anzahl : 0);
  const gruppen = $derived(quer.current ? doppelseiten(anzahl) : einzelseiten(anzahl));
  const gruppe = $derived(gruppeVonSeite(gruppen, seite));
  const sichtbar = $derived(gruppen[gruppe] ?? []);
  /** Im Ruhezustand die echte Seite (in einer Doppelseite nicht automatisch die zweite). */
  const anzeige = $derived(
    reglerWert === null ? seite + 1 : (gruppen[reglerWert]?.at(-1) ?? seite) + 1,
  );

  const fehlerText = (e: unknown) => (e instanceof Error && e.message ? e.message : 'Laden fehlgeschlagen');
  const OHNE_STAND = 'Lesestand konnte nicht geladen werden';

  async function laden() {
    const nr = ++auftrag;
    zustand = { art: 'laedt' };
    try {
      // C15: «noch kein Stand» (null) ist in Ordnung; ein Ladefehler nicht, sonst würde Seite 1
      // den echten Stand überschreiben. Dann gibt es keinen Speicherer, bis «Nochmals» gelingt.
      const [inhalt, stand] = await Promise.all([
        api.comicInhalt(id),
        api.fortschritt(id).catch((): Fortschritt | null | 'fehler' => 'fehler'),
      ]);
      if (nr !== auftrag) return;
      if (stand === 'fehler') {
        void speicherer?.beenden();
        speicherer = null;
        zustand = { art: 'fehler', text: OHNE_STAND };
        return;
      }
      const n = inhalt.seiten.length;
      seite = seiteAusLocator(stand?.locator ?? null, n);
      // C10: der Server-Stand ist der Startstand; gemeldet wird erst beim Blättern.
      void speicherer?.beenden();
      speicherer = new Speicherer(id, stand ? { start: stand } : {});
      zustand = { art: 'fertig', anzahl: n };
    } catch (e) {
      if (nr === auftrag) zustand = { art: 'fehler', text: fehlerText(e) };
    }
  }

  $effect(() => {
    void id;
    void laden();
  });

  onDestroy(() => {
    auftrag++;
    clearTimeout(klickTimer);
    void speicherer?.beenden();
  });

  // Die nächsten Gruppen vorladen, jede Adresse nur einmal.
  const vorgeladen = new Set<string>();
  $effect(() => {
    for (const g of gruppen.slice(gruppe + 1, gruppe + 1 + VORAUS)) {
      for (const s of g) {
        const url = api.seitenUrl(id, s, 'gross');
        if (vorgeladen.has(url)) continue;
        vorgeladen.add(url);
        new Image().src = url;
      }
    }
  });

  function zuGruppe(ziel: number) {
    if (zustand.art !== 'fertig' || ziel < 0 || ziel >= gruppen.length || ziel === gruppe) return;
    seite = neueSeite(gruppen, ziel, seite);
    zoomZuruecksetzen();
    speicherer?.melden(comicSetzen(seite, anzahl));
  }

  const blaettern = (richtung: 1 | -1) => zuGruppe(gruppe + richtung);

  function taste(e: KeyboardEvent) {
    if (zustand.art !== 'fertig' || e.altKey || e.ctrlKey || e.metaKey) return;
    // Pfeile im Regler gehören dem Regler.
    if (e.target instanceof HTMLInputElement) return;
    if (e.key === 'ArrowRight' || e.key === 'PageDown') {
      e.preventDefault();
      blaettern(1);
    } else if (e.key === 'ArrowLeft' || e.key === 'PageUp') {
      e.preventDefault();
      blaettern(-1);
    } else if (e.key === 'Escape') {
      if (zoom > 1) zoomZuruecksetzen();
      else leiste = false;
    }
  }

  // --- Antippen: links 30 % zurück, rechts 30 % vor, Mitte Leiste (istMitte der App) ---

  let klickTimer: ReturnType<typeof setTimeout> | undefined;
  /** Die letzte Zeigerbewegung war ein Wischen, Ziehen oder Pinch: der folgende Klick zählt nicht. */
  let bewegt = false;

  function breite(): number {
    return buehne?.getBoundingClientRect().width || window.innerWidth;
  }

  function tippen(x: number) {
    const links = buehne?.getBoundingClientRect().left ?? 0;
    const anteil = (x - links) / breite();
    if (anteil < 0.3) blaettern(-1);
    else if (anteil > 0.7) blaettern(1);
    else leiste = !leiste;
  }

  function klick(e: MouseEvent) {
    if (bewegt) {
      bewegt = false;
      return;
    }
    clearTimeout(klickTimer);
    const x = e.clientX;
    // Warten, ob ein Doppelklick folgt, nur wo er etwas tut: in der Mitte (Zoom) oder gezoomt.
    // Am Rand blättert das Antippen sofort.
    const anteil = (x - (buehne?.getBoundingClientRect().left ?? 0)) / breite();
    if (zoom === 1 && (anteil < 0.3 || anteil > 0.7)) tippen(x);
    else klickTimer = setTimeout(() => tippen(x), DOPPELKLICK_MS);
  }

  // --- Zoom und Ziehen ---

  function zoomZuruecksetzen() {
    zoom = 1;
    verschiebung = { x: 0, y: 0 };
  }

  /** Neue Fenstergrösse: die Verschiebung muss in die neuen Grenzen passen. */
  function groesseGeaendert() {
    if (zoom > 1) verschiebung = begrenzt(verschiebung.x, verschiebung.y, zoom);
  }

  /** Verschiebung so begrenzen, dass die gezoomte Seite den Rand nicht verlässt. */
  function begrenzt(x: number, y: number, z: number) {
    const r = buehne?.getBoundingClientRect();
    const mx = ((r?.width ?? 0) * (z - 1)) / 2;
    const my = ((r?.height ?? 0) * (z - 1)) / 2;
    return { x: Math.max(-mx, Math.min(mx, x)), y: Math.max(-my, Math.min(my, y)) };
  }

  /** Auf `z` zoomen, sodass der Punkt (px, py) an seiner Stelle bleibt. */
  function zoomeUm(z: number, px: number, py: number) {
    const neu = Math.max(1, Math.min(ZOOM_MAX, z));
    if (neu === 1) return zoomZuruecksetzen();
    const r = buehne?.getBoundingClientRect();
    const cx = (r?.left ?? 0) + (r?.width ?? 0) / 2;
    const cy = (r?.top ?? 0) + (r?.height ?? 0) / 2;
    // Bildpunkt unter (px, py) beim alten Zoom, dann mit dem neuen Zoom wieder dorthin schieben.
    const bx = (px - cx - verschiebung.x) / zoom;
    const by = (py - cy - verschiebung.y) / zoom;
    zoom = neu;
    verschiebung = begrenzt(px - cx - bx * neu, py - cy - by * neu, neu);
  }

  function doppelklick(e: MouseEvent) {
    clearTimeout(klickTimer);
    if (zoom > 1) zoomZuruecksetzen();
    else zoomeUm(ZOOM_DOPPELKLICK, e.clientX, e.clientY);
  }

  function rad(e: WheelEvent) {
    // Strg+Rad bzw. Zwei-Finger-Pinch auf dem Touchpad.
    if (!e.ctrlKey) return;
    e.preventDefault();
    zoomeUm(zoom * Math.exp(-e.deltaY / 200), e.clientX, e.clientY);
  }

  const zeiger = new Map<number, { x: number; y: number }>();
  let start: { x: number; y: number } | null = null;
  let pinch: { abstand: number; zoom: number } | null = null;

  const abstand = () => {
    const [a, b] = [...zeiger.values()];
    return Math.hypot(a.x - b.x, a.y - b.y);
  };
  const mitte = () => {
    const [a, b] = [...zeiger.values()];
    return { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
  };

  function zeigerRunter(e: PointerEvent) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    zeiger.set(e.pointerId, { x: e.clientX, y: e.clientY });
    // Ziehen und Wischen bleiben bei der Bühne, auch wenn der Zeiger sie verlässt.
    try {
      (e.currentTarget as HTMLElement).setPointerCapture?.(e.pointerId);
    } catch {
      // Zeiger schon weg: nichts zu fangen.
    }
    if (zeiger.size === 1) {
      start = { x: e.clientX, y: e.clientY };
      bewegt = false;
    } else if (zeiger.size === 2) {
      pinch = { abstand: abstand(), zoom };
      start = null;
      bewegt = true;
    }
  }

  function zeigerBewegt(e: PointerEvent) {
    const alt = zeiger.get(e.pointerId);
    if (!alt) return;
    zeiger.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (zeiger.size === 2 && pinch) {
      const m = mitte();
      zoomeUm((pinch.zoom * abstand()) / pinch.abstand, m.x, m.y);
    } else if (zeiger.size === 1 && zoom > 1) {
      verschiebung = begrenzt(verschiebung.x + e.clientX - alt.x, verschiebung.y + e.clientY - alt.y, zoom);
      if (start && Math.hypot(e.clientX - start.x, e.clientY - start.y) > TIPP_PX) bewegt = true;
    }
  }

  function zeigerHoch(e: PointerEvent) {
    if (!zeiger.delete(e.pointerId)) return;
    if (zeiger.size < 2) pinch = null;
    if (zeiger.size > 0 || start === null) return;
    const dx = e.clientX - start.x;
    const dy = e.clientY - start.y;
    start = null;
    if (zoom === 1 && Math.abs(dx) > WISCH_PX && Math.abs(dx) > Math.abs(dy)) {
      bewegt = true;
      blaettern(dx < 0 ? 1 : -1);
    } else if (Math.hypot(dx, dy) > TIPP_PX) {
      bewegt = true;
    }
  }

  function zeigerAbbruch(e: PointerEvent) {
    zeiger.delete(e.pointerId);
    if (zeiger.size < 2) pinch = null;
    start = null;
  }

  // --- Leiste ---

  function reglerZieht(e: Event) {
    reglerWert = Number((e.currentTarget as HTMLInputElement).value);
  }

  function reglerLos(e: Event) {
    const ziel = Number((e.currentTarget as HTMLInputElement).value);
    reglerWert = null;
    zuGruppe(ziel);
  }

  function nochmalsSeite(s: number) {
    kaputt.delete(s);
    versuch++;
  }
</script>

<svelte:window onkeydown={taste} onresize={groesseGeaendert} />

<div class="leser">
  {#if zustand.art === 'laedt'}
    <Laden />
  {:else if zustand.art === 'fehler'}
    <Laden fehler={zustand.text} nochmals={laden} />
  {:else if zustand.anzahl === 0}
    <Laden fehler="Dieser Comic hat keine Seiten." />
  {:else}
    <div
      class="buehne"
      data-testid="buehne"
      bind:this={buehne}
      role="presentation"
      onclick={klick}
      ondblclick={doppelklick}
      onwheel={rad}
      onpointerdown={zeigerRunter}
      onpointermove={zeigerBewegt}
      onpointerup={zeigerHoch}
      onpointercancel={zeigerAbbruch}
    >
      <div
        class={['seiten', { gezoomt: zoom > 1 }]}
        style:transform="translate({verschiebung.x}px, {verschiebung.y}px) scale({zoom})"
      >
        {#each sichtbar as s, i (s)}
          {#if kaputt.has(s)}
            <div class="seitenfehler" style:max-width="{100 / sichtbar.length}%">
              <p>Seite {s + 1} lässt sich nicht laden</p>
              <button type="button" class="knopf" onclick={(e) => (e.stopPropagation(), nochmalsSeite(s))}>
                Nochmals
              </button>
            </div>
          {:else}
            {#key versuch}
              <img
                src={api.seitenUrl(id, s, 'gross')}
                alt="Seite {s + 1}"
                draggable="false"
                style:max-width="{100 / sichtbar.length}%"
                style:object-position={sichtbar.length === 1 ? 'center' : i === 0 ? 'right' : 'left'}
                onerror={() => kaputt.add(s)}
              />
            {/key}
          {/if}
        {/each}
      </div>
    </div>

    {#if leiste}
      <header class="leiste oben">
        <button type="button" class="symbolknopf" aria-label="Zurück" onclick={() => zurueckOder({ seite: 'buch', id })}>
          <Symbol name="arrow_back" />
        </button>
        <span class="titel">{titel}</span>
      </header>
      <footer class="leiste unten">
        <span class="seitenangabe">Seite {anzeige} von {anzahl}</span>
        {#if gruppen.length > 1}
          <input
            type="range"
            aria-label="Seitenregler"
            min="0"
            max={gruppen.length - 1}
            step="1"
            value={reglerWert ?? gruppe}
            oninput={reglerZieht}
            onchange={reglerLos}
          />
        {/if}
      </footer>
    {/if}
  {/if}
</div>

<style>
  .leser {
    position: fixed;
    inset: 0;
    background: #000;
    color: #fff;
    overflow: hidden;
  }
  .buehne {
    position: absolute;
    inset: 0;
    overflow: hidden;
    touch-action: none;
    user-select: none;
  }
  .seiten {
    display: flex;
    justify-content: center;
    align-items: center;
    width: 100%;
    height: 100%;
    transform-origin: center;
  }
  .seiten.gezoomt {
    cursor: grab;
  }
  img {
    height: 100%;
    width: auto;
    object-fit: contain;
    -webkit-user-drag: none;
  }
  .seitenfehler {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 0.75rem;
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
  }
  .oben {
    top: 0;
    padding-top: max(0.25rem, env(safe-area-inset-top));
  }
  .unten {
    bottom: 0;
    flex-direction: column;
    padding-bottom: max(0.5rem, env(safe-area-inset-bottom));
  }
  .titel {
    font-size: 1.1rem;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .seitenangabe {
    font-size: 0.9rem;
    font-weight: 500;
  }
  input[type='range'] {
    width: 100%;
    accent-color: var(--primary);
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
