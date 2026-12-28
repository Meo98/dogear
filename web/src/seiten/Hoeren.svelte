<script lang="ts">
  // Player im Vollbild wie PlayerScreen.kt: Cover, Titel, Kapitel, Zeitachse über das ganze Buch,
  // «−30 s», ▶/⏸, «+30 s», Tempo, Schlaftimer und Kapitelliste. Die Wiedergabe selbst gehört dem
  // globalen Spieler und läuft beim Verlassen der Seite weiter.
  import { untrack } from 'svelte';
  import Cover from '../lib/ui/Cover.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import Symbol from '../lib/ui/Symbol.svelte';
  import { api } from '../lib/api/api';
  import type { HoerbuchInhalt } from '../lib/api/modelle';
  import { restText } from '../lib/format';
  import { gehe } from '../lib/router';
  import { SCHLAFTIMER_MINUTEN } from '../hoeren/schlaftimer';
  import { TEMPI, spieler } from '../hoeren/spieler.svelte';
  import { zeitText } from '../hoeren/zeitachse';

  let { id }: { id: string } = $props();

  // Beim Öffnen laden, wenn nicht schon dieses Buch läuft (dann nur anzeigen, nicht neu starten).
  $effect(() => {
    const buch = id;
    untrack(() => {
      if (spieler.buchId !== buch) void spieler.starten(buch);
    });
  });

  const meins = $derived(spieler.buchId === id);
  const bereit = $derived(meins && spieler.inhalt !== null);
  /** Reglerstellung während des Ziehens; gesprungen wird erst beim Loslassen. */
  let ziehen = $state<number | null>(null);
  const anzeige = $derived(ziehen ?? spieler.sekunden);
  let schlafOffen = $state(false);

  /** «1,25×» wie `tempoText` der App. */
  const tempoText = (t: number) => `${String(t).replace('.', ',')}×`;

  const schlafText = $derived(
    spieler.schlafRestMs !== null && !spieler.schlafKapitelende
      ? `Schlaftimer ${zeitText(spieler.schlafRestMs / 1000)}`
      : spieler.schlafKapitelende
        ? 'Schlaftimer: Kapitelende'
        : 'Schlaftimer',
  );

  /** C14: ohne vorherigen Eintrag der App (direkt geöffnete Adresse) zur Detailseite. */
  function zurueck() {
    const nav = (window as { navigation?: { currentEntry?: { index: number } | null } }).navigation;
    const vorher = nav?.currentEntry ? nav.currentEntry.index > 0 : history.length > 1;
    if (vorher) history.back();
    else gehe({ seite: 'buch', id }, undefined, true);
  }

  function schlafWahl(w: number | 'kapitel' | null) {
    schlafOffen = false;
    spieler.schlaftimer(w);
  }

  function taste(e: KeyboardEvent) {
    if (e.key === 'Escape') schlafOffen = false;
  }
</script>

<svelte:window onkeydown={taste} />

<div class="hoeren">
  <header class="leiste">
    <button type="button" class="symbolknopf" aria-label="Zurück" onclick={zurueck}>
      <Symbol name="arrow_back" />
    </button>
  </header>

  {#if meins && spieler.laedt}
    <Laden />
  {:else if !bereit}
    <!-- Fehler beim Laden, oder anderswo beendet («Von vorn», Löschen, ✕ im Mini-Player). -->
    <Laden
      fehler={meins ? (spieler.fehler ?? 'Nichts geladen') : 'Wiedergabe beendet'}
      nochmals={() => void spieler.starten(id)}
    />
  {:else if spieler.inhalt}
    {@render player(spieler.inhalt)}
  {/if}
</div>

{#snippet player(inhalt: HoerbuchInhalt)}
  <div class="player">
    <div class="cover"><Cover src={api.coverUrl(id)} titel={spieler.titel} /></div>

    <div class="kopf">
      <h1>{spieler.titel}</h1>
      {#if spieler.autor}<p class="autor">{spieler.autor}</p>{/if}
      {#if spieler.kapitelJetzt && inhalt.kapitel.length > 0}
        <p class="kapitel">
          {spieler.kapitelIndex + 1}/{inhalt.kapitel.length} · {spieler.kapitelJetzt.titel ||
            `Kapitel ${spieler.kapitelIndex + 1}`}
        </p>
      {/if}
    </div>

    {#if spieler.fehler}
      <p class="fehler" role="alert">{spieler.fehler}</p>
    {/if}

    <div class="zeitachse">
      <input
        type="range"
        aria-label="Position im Buch"
        min="0"
        max={spieler.dauer}
        step="1"
        value={anzeige}
        aria-valuetext={zeitText(anzeige)}
        oninput={(e) => (ziehen = Number(e.currentTarget.value))}
        onchange={(e) => {
          spieler.suchen(Number(e.currentTarget.value));
          ziehen = null;
        }}
      />
      <div class="zeiten">
        <span>{zeitText(anzeige)}</span>
        <span>{restText(spieler.dauer, spieler.dauer > 0 ? anzeige / spieler.dauer : 0)}</span>
      </div>
    </div>

    <div class="steuerung">
      <button type="button" class="knopf umriss" onclick={() => spieler.zurueck30()}>−30 s</button>
      <button
        type="button"
        class="knopf rund"
        aria-label={spieler.laeuft ? 'Pause' : 'Abspielen'}
        onclick={() => (spieler.laeuft ? spieler.pause() : void spieler.abspielen())}
        >{spieler.laeuft ? '⏸' : '▶'}</button
      >
      <button type="button" class="knopf umriss" onclick={() => spieler.vor30()}>+30 s</button>
    </div>

    <div class="tempi" role="group" aria-label="Tempo">
      {#each TEMPI as t (t)}
        <button
          type="button"
          class="chip"
          aria-pressed={spieler.tempoWert === t}
          onclick={() => spieler.tempo(t)}>{tempoText(t)}</button
        >
      {/each}
    </div>

    <div class="schlaf">
      <button
        type="button"
        class="knopf text"
        aria-haspopup="menu"
        aria-expanded={schlafOffen}
        onclick={() => (schlafOffen = !schlafOffen)}>{schlafText}</button
      >
      {#if schlafOffen}
        <div class="menue" role="menu">
          {#each SCHLAFTIMER_MINUTEN as n (n)}
            <button type="button" role="menuitem" class="eintrag" onclick={() => schlafWahl(n)}>{n} min</button>
          {/each}
          {#if inhalt.kapitel.length > 0}
            <button type="button" role="menuitem" class="eintrag" onclick={() => schlafWahl('kapitel')}
              >Kapitelende</button
            >
          {/if}
          <button type="button" role="menuitem" class="eintrag" onclick={() => schlafWahl(null)}>Aus</button>
        </div>
      {/if}
    </div>

    {#if inhalt.kapitel.length > 0}
      <section class="kapitelliste" aria-label="Kapitel">
        <h2>Kapitel</h2>
        <ol>
          {#each inhalt.kapitel as k, i (k.index)}
            <li>
              <button
                type="button"
                class="kapitelknopf"
                aria-current={i === spieler.kapitelIndex ? 'true' : undefined}
                onclick={() => spieler.kapitel(i)}
              >
                <span class="name">{k.titel || `Kapitel ${i + 1}`}</span>
                <span class="dauer">{zeitText(k.ende - k.start)}</span>
              </button>
            </li>
          {/each}
        </ol>
      </section>
    {/if}
  </div>
{/snippet}

<style>
  .hoeren {
    min-height: 100dvh;
    background: var(--surface);
    color: var(--on-surface);
  }
  .leiste {
    display: flex;
    align-items: center;
    padding: 0.25rem 1rem;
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
  .player {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 1rem;
    max-width: 36rem;
    margin: 0 auto;
    padding: 0 1rem 2rem;
  }
  .cover {
    width: min(16rem, 60vw);
  }
  .kopf {
    text-align: center;
  }
  h1 {
    margin: 0;
    font-size: 1.375rem;
  }
  .autor,
  .kapitel {
    margin: 0.25rem 0 0;
    color: var(--secondary);
  }
  .fehler {
    margin: 0;
    color: var(--error);
  }
  .zeitachse {
    width: 100%;
  }
  .zeitachse input {
    width: 100%;
    accent-color: var(--primary);
  }
  .zeiten {
    display: flex;
    justify-content: space-between;
    font-size: 0.875rem;
    color: var(--secondary);
    font-variant-numeric: tabular-nums;
  }
  .steuerung {
    display: flex;
    align-items: center;
    gap: 1rem;
  }
  .knopf.umriss {
    border: 1px solid var(--outline);
    background: transparent;
    color: var(--primary);
  }
  .knopf.rund {
    width: 4rem;
    height: 4rem;
    padding: 0;
    border-radius: 50%;
    font-size: 1.5rem;
  }
  .tempi {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 0.5rem;
  }
  .chip {
    height: 2rem;
    padding: 0 0.75rem;
    border: 1px solid var(--outline);
    border-radius: 0.5rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
    cursor: pointer;
  }
  .chip[aria-pressed='true'] {
    border-color: transparent;
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .schlaf {
    position: relative;
  }
  .menue {
    position: absolute;
    left: 50%;
    z-index: 2;
    transform: translateX(-50%);
    display: flex;
    flex-direction: column;
    min-width: 10rem;
    padding: 0.5rem 0;
    border-radius: 0.25rem;
    background: var(--surface-container);
    box-shadow: 0 2px 6px rgb(0 0 0 / 0.3);
  }
  .eintrag {
    padding: 0.75rem 1rem;
    border: 0;
    background: none;
    color: var(--on-surface);
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
  .eintrag:hover,
  .eintrag:focus-visible {
    background: var(--primary-container);
  }
  .kapitelliste {
    width: 100%;
  }
  .kapitelliste h2 {
    font-size: 1rem;
  }
  ol {
    margin: 0;
    padding: 0;
    list-style: none;
  }
  .kapitelknopf {
    display: flex;
    justify-content: space-between;
    gap: 1rem;
    width: 100%;
    padding: 0.75rem 0.5rem;
    border: 0;
    border-radius: 0.5rem;
    background: none;
    color: var(--on-surface);
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
  .kapitelknopf[aria-current='true'] {
    background: var(--primary-container);
    color: var(--on-primary-container);
    font-weight: 600;
  }
  .kapitelknopf .dauer {
    color: var(--secondary);
    font-variant-numeric: tabular-nums;
  }
</style>
