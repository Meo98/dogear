<script lang="ts">
  // Lieblingsgenres wählen (höchstens 8) wie GenresScreen.kt; «Speichern» führt zurück zum Start.
  import Laden from '../lib/ui/Laden.svelte';
  import { api } from '../lib/api/api';
  import type { GenreWahl } from '../lib/api/modelle';
  import { gehe } from '../lib/router';

  /** So viele Lieblingsgenres sind höchstens wählbar (wie auf dem Server). */
  const MAX_GENRES = 8;

  let genres = $state<GenreWahl[] | null>(null);
  let ladeFehler = $state<string | null>(null);
  /** Gewählte Schlüssel in der Reihenfolge der Wahl (Rangfolge für den Server). */
  let reihenfolge = $state<string[]>([]);
  /** Meldung eines gescheiterten Speicherns; das nächste Umschalten löscht sie. */
  let fehler = $state<string | null>(null);
  let speichert = $state(false);

  async function laden() {
    ladeFehler = null;
    genres = null;
    try {
      const liste = await api.genres();
      // Ein doppelter Schlüssel vom Server zählt einmal.
      reihenfolge = [...new Set(liste.filter((g) => g.gewaehlt).map((g) => g.schluessel))];
      genres = liste;
    } catch (e) {
      ladeFehler = e instanceof Error ? e.message : 'Laden fehlgeschlagen';
    }
  }

  function umschalten(schluessel: string) {
    if (reihenfolge.includes(schluessel)) reihenfolge = reihenfolge.filter((s) => s !== schluessel);
    else if (reihenfolge.length < MAX_GENRES) reihenfolge = [...reihenfolge, schluessel];
    else return;
    fehler = null;
  }

  async function speichern() {
    if (speichert || genres == null) return;
    speichert = true;
    try {
      await api.genresSetzen(reihenfolge);
      gehe({ seite: 'start' });
    } catch (e) {
      fehler = e instanceof Error ? e.message : 'Speichern fehlgeschlagen';
    } finally {
      speichert = false;
    }
  }

  void laden();
</script>

<section class="genres">
  <h1>Lieblingsgenres</h1>
  {#if genres == null}
    <Laden fehler={ladeFehler} nochmals={laden} />
  {:else}
    <p>Wähle, wovon du mehr sehen willst.</p>
    <div class="chips">
      <!-- Schlüssel mit Index: ein doppelter Schlüssel vom Server liesse den Block sonst abstürzen. -->
      {#each genres as g, i (`${i}:${g.schluessel}`)}
        <!-- Bei acht Genres sind die übrigen gesperrt; gewählte bleiben zum Abwählen offen. -->
        <button
          type="button"
          class="chip"
          aria-pressed={reihenfolge.includes(g.schluessel)}
          disabled={!reihenfolge.includes(g.schluessel) && reihenfolge.length >= MAX_GENRES}
          onclick={() => umschalten(g.schluessel)}
        >
          {g.ausLesen ? `${g.name} · aus deinem Lesen` : g.name}
        </button>
      {/each}
    </div>
    <p class="anzahl">{reihenfolge.length} von {MAX_GENRES} gewählt</p>
    {#if fehler}<p class="fehler" role="alert">{fehler}</p>{/if}
    <button type="button" class="knopf speichern" disabled={speichert} onclick={speichern}>Speichern</button>
  {/if}
</section>

<style>
  .genres {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
    max-width: 48rem;
  }
  h1 {
    margin: 0;
    font-size: 1.375rem;
    font-weight: 400;
  }
  p {
    margin: 0;
  }
  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }
  .chip {
    height: 2rem;
    padding: 0 1rem;
    border: 1px solid var(--outline);
    border-radius: 0.5rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
    font-size: 0.875rem;
    cursor: pointer;
  }
  .chip[aria-pressed='true'] {
    border-color: transparent;
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .chip:disabled {
    opacity: 0.38;
    cursor: default;
  }
  .chip:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .anzahl {
    font-size: 0.75rem;
  }
  .fehler {
    color: var(--error);
  }
  .speichern {
    align-self: stretch;
  }
</style>
