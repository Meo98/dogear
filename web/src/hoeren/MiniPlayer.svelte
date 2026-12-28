<script lang="ts">
  // Mini-Player wie MiniPlayer.kt: solange ein Hörbuch geladen ist, unten über der Navigation bzw. unten
  // im Inhalt neben der Rail. Antippen öffnet den Player, ▶/⏸ steuert, ✕ schliesst (Stelle wird gesichert).
  import Verweis from '../lib/Verweis.svelte';
  import { api } from '../lib/api/api';
  import { spieler } from './spieler.svelte';

  const anteil = $derived(spieler.dauer > 0 ? Math.min(1, spieler.sekunden / spieler.dauer) : 0);
  /** Cover, das nicht lädt (Buch-ID): dann nur die Fläche. */
  let kaputt = $state<string | null>(null);
</script>

{#if spieler.buchId}
  {@render mini(spieler.buchId)}
{/if}

{#snippet mini(id: string)}
  <div class="mini" role="region" aria-label="Wiedergabe">
    <Verweis ziel={{ seite: 'hoeren', id }} class="oeffnen">
      {#snippet kinder()}
        {#if kaputt === id}
          <span class="bild" aria-hidden="true"></span>
        {:else}
          <img class="bild" src={api.coverUrl(id)} alt="" onerror={() => (kaputt = id)} />
        {/if}
        <span class="texte">
          <span class="titel">{spieler.titel || 'Hörbuch'}</span>
          {#if spieler.fehler}
            <span class="zeile fehler">{spieler.fehler}</span>
          {:else if spieler.kapitelJetzt?.titel}
            <span class="zeile">{spieler.kapitelJetzt.titel}</span>
          {:else if spieler.autor}
            <span class="zeile">{spieler.autor}</span>
          {/if}
        </span>
      {/snippet}
    </Verweis>
    <button
      type="button"
      class="knopf-rund"
      aria-label={spieler.laeuft ? 'Pause' : 'Abspielen'}
      disabled={spieler.inhalt === null}
      onclick={() => (spieler.laeuft ? spieler.pause() : void spieler.abspielen())}
      >{spieler.laeuft ? '⏸' : '▶'}</button
    >
    <button type="button" class="knopf-rund klein" aria-label="Wiedergabe schliessen" onclick={() => void spieler.beenden()}
      >✕</button
    >
    <div class="balken" aria-hidden="true"><div style:width="{anteil * 100}%"></div></div>
  </div>
{/snippet}

<style>
  .mini {
    position: relative;
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.5rem 0.75rem;
    overflow: hidden;
    border-radius: 0.75rem;
    background: var(--primary-container);
    color: var(--on-primary-container);
    box-shadow: 0 1px 4px rgb(0 0 0 / 0.25);
  }
  .mini :global(.oeffnen) {
    display: flex;
    flex: 1;
    align-items: center;
    gap: 0.75rem;
    min-width: 0;
    color: inherit;
    text-decoration: none;
  }
  .bild {
    width: 2.5rem;
    height: 2.5rem;
    flex: none;
    border-radius: 0.25rem;
    object-fit: cover;
    background: var(--surface-container);
  }
  .texte {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }
  .titel,
  .zeile {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  .titel {
    font-weight: 600;
  }
  .zeile {
    font-size: 0.875rem;
  }
  .fehler {
    color: var(--error);
  }
  .knopf-rund {
    display: grid;
    place-items: center;
    width: 2.75rem;
    height: 2.75rem;
    flex: none;
    border: 0;
    border-radius: 50%;
    background: var(--primary);
    color: var(--on-primary);
    font-size: 1.1rem;
    cursor: pointer;
  }
  .knopf-rund.klein {
    width: 2.25rem;
    height: 2.25rem;
    background: transparent;
    color: inherit;
    font-size: 1rem;
  }
  .knopf-rund:disabled {
    opacity: 0.6;
    cursor: default;
  }
  .knopf-rund:focus-visible,
  .mini :global(.oeffnen:focus-visible) {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .balken {
    position: absolute;
    inset: auto 0 0 0;
    height: 3px;
    background: rgb(0 0 0 / 0.1);
  }
  .balken > div {
    height: 100%;
    background: var(--primary);
  }
</style>
