<script lang="ts">
  // Bibliothek wie BibliothekScreen.kt: Filter-Chips «Alle | Bücher | Hörbücher», darunter das Raster.
  // Der Filter steht in der URL (?typ=), damit Zurück, Neuladen und Links ihn behalten.
  import Kachel from '../lib/ui/Kachel.svelte';
  import Raster from '../lib/ui/Raster.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { api } from '../lib/api/api';
  import type { BuchKurz } from '../lib/api/modelle';
  import { gehe, route } from '../lib/router';

  type Typ = 'buecher' | 'hoerbuecher' | undefined;

  /** Chips wie BibliothekFilter; `typ` ist der Abfrageparameter des Servers (undefined = alle). */
  const FILTER: { titel: string; typ: Typ }[] = [
    { titel: 'Alle', typ: undefined },
    { titel: 'Bücher', typ: 'buecher' },
    { titel: 'Hörbücher', typ: 'hoerbuecher' },
  ];

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; buecher: BuchKurz[] };

  const typ = $derived<Typ>(route.ziel.seite === 'bibliothek' ? route.ziel.typ : undefined);

  let zustand = $state<Zustand>({ art: 'laedt' });
  /** Zählt die Ladeaufträge: eine späte Antwort eines alten Filters darf die neue nicht überschreiben. */
  let auftrag = 0;

  const buecher = $derived(zustand.art === 'fertig' ? zustand.buecher : []);

  /** Neueste zuerst (nach `hinzugefuegt` absteigend). */
  const sortiert = (liste: BuchKurz[]) => [...liste].sort((a, b) => b.hinzugefuegt - a.hinzugefuegt);

  /** `still` lässt die alte Liste stehen; ein Fehler ersetzt sie dann nicht. */
  async function laden(t: Typ, still = false) {
    const nr = ++auftrag;
    if (!still) zustand = { art: 'laedt' };
    try {
      const liste = await api.bibliothek(t);
      if (nr === auftrag) zustand = { art: 'fertig', buecher: sortiert(liste) };
    } catch (e) {
      if (nr === auftrag && !still) {
        zustand = { art: 'fehler', text: e instanceof Error ? e.message : 'Laden fehlgeschlagen' };
      }
    }
  }

  // Neu laden, sobald der Filter (die URL) wechselt.
  $effect(() => {
    void laden(typ);
  });

  // Zurück aus dem Leser in einem anderen Tab: Fortschritt still neu holen (wie LifecycleResumeEffect).
  $effect(() => {
    const wechsel = () => {
      if (document.visibilityState !== 'hidden' && zustand.art === 'fertig') void laden(typ, true);
    };
    document.addEventListener('visibilitychange', wechsel);
    return () => document.removeEventListener('visibilitychange', wechsel);
  });

  function waehlen(t: Typ) {
    if (t === typ) return;
    gehe(t ? { seite: 'bibliothek', typ: t } : { seite: 'bibliothek' }, undefined, true);
  }
</script>

<div class="bibliothek">
  <div class="filter" role="group" aria-label="Filter">
    {#each FILTER as f (f.titel)}
      <button
        type="button"
        class={['chip', { gewaehlt: f.typ === typ }]}
        aria-pressed={f.typ === typ}
        onclick={() => waehlen(f.typ)}>{f.titel}</button
      >
    {/each}
  </div>

  {#if zustand.art === 'laedt'}
    <Laden />
  {:else if zustand.art === 'fehler'}
    <Laden fehler={zustand.text} nochmals={() => void laden(typ)} />
  {:else if buecher.length === 0}
    <p class="leer">Noch keine Bücher</p>
  {:else}
    <Raster>
      {#snippet kinder()}
        {#each buecher as buch (buch.id)}<Kachel {buch} />{/each}
      {/snippet}
    </Raster>
  {/if}
</div>

<style>
  .bibliothek {
    display: flex;
    flex-direction: column;
    gap: 1rem;
  }
  .filter {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }
  /* Filter-Chip wie FilterChip in der App. */
  .chip {
    height: 2rem;
    padding: 0 1rem;
    border: 1px solid var(--outline);
    border-radius: 0.5rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
    font-size: 0.875rem;
    font-weight: 500;
    cursor: pointer;
  }
  .chip.gewaehlt {
    border-color: transparent;
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .chip:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .leer {
    margin: 2rem 0;
    text-align: center;
    color: var(--secondary);
  }
</style>
