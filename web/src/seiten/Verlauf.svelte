<script lang="ts" module>
  import type { VerlaufEintrag } from '../lib/api/modelle';
  import { datum, prozent, restText } from '../lib/format';

  /** Standzeile wie `standZeile` in der App: «37 % · zuletzt …», «2:14 h übrig · zuletzt …» oder «Abgeschlossen am …». */
  function standZeile(e: VerlaufEintrag): string {
    if (e.fertigAm != null) return `Abgeschlossen am ${datum(e.fertigAm)}`;
    const { fortschritt: anteil, dauerSekunden: dauer, format } = e.buch;
    const stand =
      format === 'HOERBUCH' && dauer != null && anteil != null
        ? restText(dauer, anteil)
        : anteil != null
          ? prozent(anteil)
          : null;
    return [stand, `zuletzt ${datum(e.zuletzt)}`].filter((t) => t != null).join(' · ');
  }
</script>

<script lang="ts">
  // Verlauf wie in der App: Reiter «Gelesen & gehört» (Vorgabe) und «Meine Anfragen».
  // Der Reiter steht in der URL (/verlauf bzw. /verlauf/anfragen).
  import Anfragen from './Anfragen.svelte';
  import Cover from '../lib/ui/Cover.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import Verweis from '../lib/Verweis.svelte';
  import { api } from '../lib/api/api';
  import { gehe, route } from '../lib/router';

  type Daten = { zuletzt: VerlaufEintrag[]; abgeschlossen: VerlaufEintrag[] };
  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; daten: Daten };

  const reiter = $derived(route.ziel.seite === 'verlauf' && route.ziel.reiter === 'anfragen' ? 'anfragen' : 'gelesen');

  const REITER = [
    { id: 'gelesen', titel: 'Gelesen & gehört' },
    { id: 'anfragen', titel: 'Meine Anfragen' },
  ] as const;

  let zustand = $state<Zustand>({ art: 'laedt' });

  /** Angefangene nach `zuletzt`, abgeschlossene nach `fertigAm`, jeweils neueste zuerst. */
  function aufteilen(alle: VerlaufEintrag[]): Daten {
    return {
      zuletzt: alle.filter((e) => e.fertigAm == null).sort((a, b) => b.zuletzt - a.zuletzt),
      abgeschlossen: alle.filter((e) => e.fertigAm != null).sort((a, b) => b.fertigAm! - a.fertigAm!),
    };
  }

  /** `still` lässt die alte Anzeige stehen; ein Fehler ersetzt sie dann nicht. */
  async function laden(still = false) {
    if (!still) zustand = { art: 'laedt' };
    try {
      zustand = { art: 'fertig', daten: aufteilen(await api.verlauf()) };
    } catch (e) {
      if (!still) zustand = { art: 'fehler', text: e instanceof Error && e.message ? e.message : 'Laden fehlgeschlagen' };
    }
  }

  // Beim Öffnen des Reiters laden; zurück aus dem Leser in einem anderen Tab: still neu holen.
  $effect(() => {
    if (reiter !== 'gelesen') return;
    void laden();
    const wechsel = () => {
      if (document.visibilityState === 'visible' && zustand.art === 'fertig') void laden(true);
    };
    document.addEventListener('visibilitychange', wechsel);
    return () => document.removeEventListener('visibilitychange', wechsel);
  });

  function waehlen(id: 'gelesen' | 'anfragen') {
    if (id === reiter) return;
    gehe(id === 'anfragen' ? { seite: 'verlauf', reiter: 'anfragen' } : { seite: 'verlauf' }, undefined, true);
  }
</script>

{#snippet abschnitt(titel: string, eintraege: VerlaufEintrag[])}
  <section class="abschnitt" aria-labelledby="verlauf-{titel}">
    <h2 id="verlauf-{titel}">{titel}</h2>
    <ul class="liste">
      {#each eintraege as e, i (`${e.buch.id}-${i}`)}
        <li>
          <Verweis ziel={{ seite: 'buch', id: e.buch.id }} class="verlauf-zeile">
            {#snippet kinder()}
              <span class="cover"><Cover src={api.coverUrl(e.buch.id)} titel={e.buch.titel} /></span>
              <span class="text">
                <span class="titel">{e.buch.titel}</span>
                {#if e.buch.autor}<span class="klein">{e.buch.autor}</span>{/if}
                <span class="klein">{standZeile(e)}</span>
              </span>
            {/snippet}
          </Verweis>
        </li>
      {/each}
    </ul>
  </section>
{/snippet}

<div class="verlauf">
  <div class="reiter" role="tablist" aria-label="Verlauf">
    {#each REITER as r (r.id)}
      <button
        type="button"
        role="tab"
        id="reiter-{r.id}"
        aria-selected={r.id === reiter}
        aria-controls="reiter-inhalt"
        class={['tab', { gewaehlt: r.id === reiter }]}
        onclick={() => waehlen(r.id)}>{r.titel}</button
      >
    {/each}
  </div>

  <div id="reiter-inhalt" role="tabpanel" aria-labelledby="reiter-{reiter}">
    {#if reiter === 'anfragen'}
      <Anfragen />
    {:else if zustand.art === 'laedt'}
      <Laden />
    {:else if zustand.art === 'fehler'}
      <Laden fehler={zustand.text} nochmals={() => void laden()} />
    {:else if zustand.daten.zuletzt.length === 0 && zustand.daten.abgeschlossen.length === 0}
      <p class="leer">Noch nichts gelesen oder gehört</p>
    {:else}
      {#if zustand.daten.zuletzt.length > 0}{@render abschnitt('Zuletzt', zustand.daten.zuletzt)}{/if}
      {#if zustand.daten.abgeschlossen.length > 0}{@render abschnitt('Abgeschlossen', zustand.daten.abgeschlossen)}{/if}
    {/if}
  </div>
</div>

<style>
  .verlauf {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
  }
  /* Reiter wie PrimaryTabRow: Unterstrich unter dem gewählten. */
  .reiter {
    display: flex;
    border-bottom: 1px solid var(--outline-variant, var(--outline));
  }
  .tab {
    flex: 1;
    height: 3rem;
    padding: 0 1rem;
    border: none;
    border-bottom: 3px solid transparent;
    background: transparent;
    color: var(--secondary);
    font: inherit;
    font-size: 0.875rem;
    font-weight: 500;
    cursor: pointer;
  }
  .tab.gewaehlt {
    border-bottom-color: var(--primary);
    color: var(--primary);
  }
  .tab:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: -2px;
  }
  .abschnitt h2 {
    margin: 0.75rem 0 0.25rem;
    font-size: 1rem;
    font-weight: 500;
  }
  .liste {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    margin: 0;
    padding: 0;
    list-style: none;
  }
  .verlauf :global(.verlauf-zeile) {
    display: flex;
    align-items: center;
    gap: 0.75rem;
    padding: 0.5rem;
    margin: 0 -0.5rem;
    border-radius: 0.5rem;
    color: inherit;
    text-decoration: none;
  }
  .verlauf :global(.verlauf-zeile:hover) {
    background: color-mix(in srgb, var(--on-surface) 8%, transparent);
  }
  .verlauf :global(.verlauf-zeile:focus-visible) {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .cover {
    flex-shrink: 0;
    width: 3.5rem;
  }
  .text {
    display: flex;
    flex-direction: column;
    gap: 0.125rem;
    min-width: 0;
  }
  .titel {
    display: -webkit-box;
    overflow: hidden;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    font-weight: 500;
  }
  .klein {
    overflow: hidden;
    color: var(--secondary);
    font-size: 0.8125rem;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .leer {
    margin: 2rem 0;
    text-align: center;
    color: var(--secondary);
  }
</style>
