<script lang="ts">
  // Hauptnavigation: unten als Leiste (schmal) oder links als Rail (breit).
  import Verweis from '../Verweis.svelte';
  import Symbol, { type SymbolName } from './Symbol.svelte';
  import type { Ziel } from '../router';

  let { lage, aktiv }: { lage: 'unten' | 'links'; aktiv: Ziel['seite'] } = $props();

  const EINTRAEGE: { text: string; ziel: Ziel; symbol: SymbolName }[] = [
    { text: 'Start', ziel: { seite: 'start' }, symbol: 'home' },
    { text: 'Bibliothek', ziel: { seite: 'bibliothek' }, symbol: 'list' },
    { text: 'Suchen', ziel: { seite: 'suche' }, symbol: 'search' },
    { text: 'Verlauf', ziel: { seite: 'verlauf' }, symbol: 'date_range' },
  ];
</script>

<nav class="navigation" data-lage={lage} aria-label="Hauptnavigation">
  {#each EINTRAEGE as e (e.text)}
    <Verweis
      ziel={e.ziel}
      class="eintrag"
      aria-current={aktiv === e.ziel.seite ? 'page' : undefined}
    >
      {#snippet kinder()}
        <span class="pille"><Symbol name={e.symbol} /></span>
        <span class="text">{e.text}</span>
      {/snippet}
    </Verweis>
  {/each}
</nav>

<style>
  .navigation {
    display: flex;
    background: var(--surface-container);
  }
  .navigation[data-lage='unten'] {
    justify-content: space-around;
    padding: 0.5rem 0 calc(0.5rem + env(safe-area-inset-bottom));
  }
  .navigation[data-lage='links'] {
    flex-direction: column;
    gap: 0.75rem;
    width: 5rem;
    padding: 1rem 0;
    /* Rail ohne eigene Fläche, damit sie nicht mitten im Bild endet. */
    background: var(--surface);
    align-items: center;
  }
  .navigation :global(.eintrag) {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 0.25rem;
    min-width: 4rem;
    color: var(--on-surface);
    text-decoration: none;
    font-size: 0.75rem;
    font-weight: 500;
  }
  .pille {
    display: grid;
    place-items: center;
    width: 4rem;
    height: 2rem;
    border-radius: 1rem;
  }
  .navigation :global(.eintrag[aria-current='page'] .pille) {
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .navigation :global(.eintrag:focus-visible) {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
    border-radius: 0.5rem;
  }
</style>
