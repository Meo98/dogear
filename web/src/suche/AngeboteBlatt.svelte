<script lang="ts">
  // Blatt «Andere Version» wie AngeboteBlatt.kt: Angebote zu einem Fund; ein Klick fordert genau dieses an.
  // Einmal in App.svelte eingehängt; der Zustand liegt im globalen `anforderer`.
  import Blatt from '../lib/ui/Blatt.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import type { Angebot } from '../lib/api/modelle';
  import { groesse } from '../lib/format';
  import { anforderer } from './anforderer.svelte';

  const blatt = $derived(anforderer.blatt);

  const ARTEN = [
    { titel: 'Buch', art: 'BUCH' },
    { titel: 'Hörbuch', art: 'HOERBUCH' },
  ] as const;

  /** «EPUB · 12.3 MB · Quelle», fehlende Teile fallen weg. */
  const zeile = (o: Angebot) =>
    [o.format?.toUpperCase(), o.groesse != null ? groesse(o.groesse) : null, o.quelle].filter((t) => t).join(' · ');

  function waehlen(o: Angebot) {
    const b = anforderer.blatt;
    if (!b) return;
    void anforderer.anfordern(b.fund, b.art, o.angebotId);
    anforderer.blattSchliessen();
  }
</script>

<Blatt offen={blatt != null} titel={blatt?.fund.titel ?? ''} schliessen={() => anforderer.blattSchliessen()}>
  {#snippet kinder()}
    {#if blatt}
      <div class="arten" role="group" aria-label="Art">
        {#each ARTEN as a (a.art)}
          <button
            type="button"
            class={['chip', { gewaehlt: blatt.art === a.art }]}
            aria-pressed={blatt.art === a.art}
            onclick={() => void anforderer.blattArt(a.art)}>{a.titel}</button
          >
        {/each}
      </div>
      {#if blatt.angebote.art === 'laedt'}
        <Laden />
        <p class="hinweis">Suche in den Quellen … das kann eine Minute dauern</p>
      {:else if blatt.angebote.art === 'fehler'}
        <Laden fehler={blatt.angebote.text} nochmals={() => void anforderer.blattNochmals()} />
      {:else if blatt.angebote.wert.length === 0}
        <p class="leer">Keine Angebote gefunden.</p>
      {:else}
        <ul class="liste">
          {#each blatt.angebote.wert as o (o.angebotId)}
            <li>
              <button type="button" class="angebot" onclick={() => waehlen(o)}>
                <span class="titel">{o.titel}</span>
                <span class="klein">{zeile(o)}</span>
              </button>
            </li>
          {/each}
        </ul>
      {/if}
    {/if}
  {/snippet}
</Blatt>

<style>
  .arten {
    display: flex;
    gap: 0.5rem;
    margin-bottom: 0.75rem;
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
    font-weight: 500;
    cursor: pointer;
  }
  .chip.gewaehlt {
    border-color: transparent;
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .chip:focus-visible,
  .angebot:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .hinweis,
  .leer {
    margin: 0;
    text-align: center;
    color: var(--secondary);
    font-size: 0.875rem;
  }
  .liste {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    margin: 0;
    padding: 0;
    list-style: none;
  }
  .angebot {
    display: flex;
    flex-direction: column;
    width: 100%;
    padding: 0.5rem;
    border: none;
    border-radius: 0.5rem;
    background: none;
    color: var(--on-surface);
    font: inherit;
    text-align: start;
    cursor: pointer;
  }
  .angebot:hover {
    background: var(--primary-container);
  }
  .titel {
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    overflow: hidden;
    overflow-wrap: anywhere;
    font-size: 0.875rem;
  }
  .klein {
    color: var(--secondary);
    font-size: 0.75rem;
  }
</style>
