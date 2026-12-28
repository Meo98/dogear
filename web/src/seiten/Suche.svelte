<script lang="ts">
  // Suche wie SucheScreen.kt/SucheViewModel.kt: die eigene Bibliothek und die Funde aus den Quellen.
  // Gesucht wird im Feld der oberen Leiste (Rahmen, C12); der Suchtext steht als ?q= in der URL
  // (Zurück, Neuladen, Links). Enter mit demselben Text lädt über `suchlauf` neu.
  import { untrack } from 'svelte';
  import Kachel from '../lib/ui/Kachel.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import Reihe from '../lib/ui/Reihe.svelte';
  import FundZeile from '../suche/FundZeile.svelte';
  import { suchlauf } from '../suche/suchlauf.svelte';
  import { api } from '../lib/api/api';
  import type { Suchergebnis } from '../lib/api/modelle';
  import { route } from '../lib/router';

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; e: Suchergebnis };

  const q = $derived(route.ziel.seite === 'suche' ? (route.ziel.q ?? '') : '');

  /** null = noch nichts gesucht (leeres Feld). */
  let zustand = $state<Zustand | null>(null);
  /** Abbruch der laufenden Suche: eine überholte Antwort schreibt nie mehr in die Seite. */
  let laufend: AbortController | null = null;

  async function suchen(t: string) {
    laufend?.abort();
    laufend = null;
    if (!t) {
      zustand = null;
      return;
    }
    const abbruch = new AbortController();
    laufend = abbruch;
    zustand = { art: 'laedt' };
    try {
      const e = await api.suche(t, abbruch.signal);
      if (!abbruch.signal.aborted) zustand = { art: 'fertig', e };
    } catch (e) {
      if (!abbruch.signal.aborted) zustand = { art: 'fehler', text: e instanceof Error ? e.message : 'Suche fehlgeschlagen' };
    }
  }

  // Die URL bestimmt die Suche: neues q (oder «neu suchen») → suchen.
  $effect(() => {
    const t = q;
    void suchlauf.nr;
    untrack(() => void suchen(t));
  });

  $effect(() => () => laufend?.abort());
</script>

<div class="suche">
  {#if zustand?.art === 'laedt'}
    <Laden />
  {:else if zustand?.art === 'fehler'}
    <Laden fehler={zustand.text} nochmals={() => void suchen(q)} />
  {:else if zustand?.art === 'fertig'}
    {@render treffer(zustand.e)}
  {/if}
</div>

{#snippet treffer(e: Suchergebnis)}
  {#if e.bibliothek.length > 0}
    <Reihe titel="In deiner Bibliothek">
      {#snippet kinder()}
        {#each e.bibliothek as buch (buch.id)}<div class="kachel-ort"><Kachel {buch} /></div>{/each}
      {/snippet}
    </Reihe>
  {/if}
  <section class="quellen">
    <h2>Aus deinen Quellen</h2>
    {#if e.quellenHinweis}
      <p class="hinweis">{e.quellenHinweis}</p>
    {:else if e.quellen.length === 0}
      <p>Keine Treffer in den Quellen.</p>
    {/if}
    {#each e.quellen as fund (fund.quelleId)}<FundZeile {fund} />{/each}
  </section>
{/snippet}

<style>
  .suche {
    display: flex;
    flex-direction: column;
    gap: 1rem;
    max-width: 60rem;
    margin: 0 auto;
  }
  .kachel-ort {
    flex: 0 0 110px;
    width: 110px;
  }
  .quellen {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
  }
  h2 {
    margin: 0;
    font-size: 1rem;
    font-weight: 500;
  }
  p {
    margin: 0;
  }
  .hinweis {
    color: var(--error);
  }
</style>
