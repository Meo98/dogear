<script lang="ts">
  // Leser-Seite im Vollbild: lädt das Buch und wählt den Leser nach dem Format. CBR/CBZ öffnet der
  // Comic-Leser; EPUB und PDF laden Readium bzw. PDF.js per dynamischem import(), damit sie nur bei
  // Bedarf geladen werden.
  import Laden from '../lib/ui/Laden.svelte';
  import Symbol from '../lib/ui/Symbol.svelte';
  import ComicLeser from '../lesen/comic/ComicLeser.svelte';
  import { api } from '../lib/api/api';
  import type { BuchDetail } from '../lib/api/modelle';
  import { zurueckOder } from '../lib/router';

  let { id }: { id: string } = $props();

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; buch: BuchDetail };
  let zustand = $state<Zustand>({ art: 'laedt' });
  let auftrag = 0;

  async function laden() {
    const nr = ++auftrag;
    zustand = { art: 'laedt' };
    try {
      const buch = await api.buch(id);
      if (nr === auftrag) zustand = { art: 'fertig', buch };
    } catch (e) {
      if (nr === auftrag) {
        zustand = { art: 'fehler', text: e instanceof Error && e.message ? e.message : 'Laden fehlgeschlagen' };
      }
    }
  }

  $effect(() => {
    void id;
    void laden();
  });
</script>

{#if zustand.art === 'fertig' && (zustand.buch.kurz.format === 'CBR' || zustand.buch.kurz.format === 'CBZ')}
  <ComicLeser {id} titel={zustand.buch.kurz.titel} />
{:else if zustand.art === 'fertig' && zustand.buch.kurz.format === 'EPUB'}
  {#await import('../lesen/epub/EpubLeser.svelte')}
    <Laden />
  {:then { default: EpubLeser }}
    <EpubLeser {id} titel={zustand.buch.kurz.titel} />
  {:catch}
    <Laden fehler="Leser konnte nicht geladen werden" nochmals={() => location.reload()} />
  {/await}
{:else if zustand.art === 'fertig' && zustand.buch.kurz.format === 'PDF'}
  {#await import('../lesen/pdf/PdfLeser.svelte')}
    <Laden />
  {:then { default: PdfLeser }}
    <PdfLeser {id} titel={zustand.buch.kurz.titel} />
  {:catch}
    <Laden fehler="Leser konnte nicht geladen werden" nochmals={() => location.reload()} />
  {/await}
{:else}
  <div class="lesen">
    <header class="leiste">
      <button type="button" class="symbolknopf" aria-label="Zurück" onclick={() => zurueckOder({ seite: 'buch', id })}>
        <Symbol name="arrow_back" />
      </button>
      {#if zustand.art === 'fertig'}<span class="titel">{zustand.buch.kurz.titel}</span>{/if}
    </header>
    {#if zustand.art === 'laedt'}
      <Laden />
    {:else if zustand.art === 'fehler'}
      <Laden fehler={zustand.text} nochmals={laden} />
    {:else}
      <Laden fehler="Format wird noch nicht unterstützt" />
    {/if}
  </div>
{/if}

<style>
  .lesen {
    min-height: 100dvh;
    background: var(--surface);
    color: var(--on-surface);
  }
  .leiste {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.25rem 1rem;
  }
  .titel {
    font-size: 1.1rem;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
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
