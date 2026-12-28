<script lang="ts">
  // Waagrecht scrollbare Reihe mit Überschrift; ab 840 px mit Pfeil-Knöpfen.
  import type { Snippet } from 'svelte';
  import { MediaQuery } from 'svelte/reactivity';

  let { titel, kinder }: { titel: string; kinder: Snippet } = $props();

  const breit = new MediaQuery('(min-width: 840px)');
  const id = $props.id();
  let liste: HTMLElement | undefined = $state();

  function blaettern(richtung: -1 | 1) {
    if (!liste) return;
    liste.scrollBy?.({ left: richtung * liste.clientWidth * 0.8, behavior: 'smooth' });
  }
</script>

<section class="reihe" aria-labelledby="{id}-titel">
  <div class="kopf">
    <h2 id="{id}-titel">{titel}</h2>
    {#if breit.current}
      <div class="pfeile">
        <button type="button" aria-label="Zurückblättern" onclick={() => blaettern(-1)}>‹</button>
        <button type="button" aria-label="Weiterblättern" onclick={() => blaettern(1)}>›</button>
      </div>
    {/if}
  </div>
  <div class="liste" bind:this={liste}>{@render kinder()}</div>
</section>

<style>
  .reihe {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
  }
  .kopf {
    display: flex;
    align-items: center;
    justify-content: space-between;
  }
  h2 {
    margin: 0;
    font-size: 1rem;
    font-weight: 500;
  }
  .pfeile {
    display: flex;
    gap: 0.25rem;
  }
  .pfeile button {
    width: 2.5rem;
    height: 2.5rem;
    border: none;
    border-radius: 50%;
    background: var(--surface-container);
    color: var(--on-surface);
    font-size: 1.5rem;
    line-height: 1;
    cursor: pointer;
  }
  .pfeile button:focus-visible {
    outline: 2px solid var(--primary);
  }
  .liste {
    display: grid;
    grid-auto-flow: column;
    grid-auto-columns: 110px;
    gap: 0.75rem;
    overflow-x: auto;
    scroll-snap-type: x proximity;
    scrollbar-width: thin;
    padding-bottom: 0.25rem;
  }
  .liste > :global(*) {
    scroll-snap-align: start;
  }
  @media (min-width: 840px) {
    .liste {
      grid-auto-columns: 140px;
    }
  }
</style>
