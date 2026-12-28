<script lang="ts">
  // Fundkarte der Trefferliste wie FundZeile in SucheScreen.kt: Cover, Titel, Autor · Jahr, darunter die
  // Knöpfe. Klick auf Cover/Titel öffnet die Fund-Seite (der Fund reist in history.state mit).
  import Cover from '../lib/ui/Cover.svelte';
  import AnfordernKnopf from './AnfordernKnopf.svelte';
  import type { Fund } from '../lib/api/modelle';
  import { gehe } from '../lib/router';
  import { anforderer } from './anforderer.svelte';

  let { fund }: { fund: Fund } = $props();

  const zeile = $derived(
    [fund.autoren.length > 0 ? fund.autoren.join(', ') : null, fund.jahr?.toString()].filter((t) => t).join(' · '),
  );
</script>

<article class="fund">
  <button type="button" class="oeffnen" onclick={() => gehe({ seite: 'fund' }, $state.snapshot(fund))}>
    <span class="cover"><Cover src={fund.coverUrl} titel={fund.titel} /></span>
    <span class="angaben">
      <span class="titel">{fund.titel}</span>
      {#if zeile}<span class="klein">{zeile}</span>{/if}
    </span>
  </button>
  <div class="knoepfe">
    <AnfordernKnopf {fund} art="BUCH" />
    <AnfordernKnopf {fund} art="HOERBUCH" />
    <button type="button" class="knopf text" onclick={() => void anforderer.blattOeffnen(fund)}>Andere Version</button>
  </div>
</article>

<style>
  .fund {
    display: grid;
    grid-template-columns: 72px 1fr;
    gap: 0.5rem 0.75rem;
    padding: 0.75rem;
    border: 1px solid var(--outline);
    border-radius: 0.75rem;
  }
  .oeffnen {
    display: contents;
    color: inherit;
    font: inherit;
    text-align: start;
    cursor: pointer;
  }
  .oeffnen:focus-visible .titel {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .cover {
    grid-row: span 2;
    width: 72px;
  }
  .angaben {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    min-width: 0;
  }
  .titel {
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    overflow: hidden;
    font-weight: 500;
  }
  .klein {
    color: var(--secondary);
    font-size: 0.875rem;
  }
  /* Untereinander: bricht auch bei grosser Schrift nie um (wie in der App). */
  .knoepfe {
    grid-column: 2;
    display: flex;
    flex-direction: column;
    align-items: stretch;
    gap: 0.5rem;
    min-width: 0;
  }
</style>
