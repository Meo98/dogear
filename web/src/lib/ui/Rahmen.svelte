<script lang="ts">
  // Seitenrahmen: Leiste oben mit Suche, Navigation unten (schmal) bzw. links (ab 840 px).
  // Leser, Player und Anmeldung laufen ohne Rahmen im Vollbild.
  import { untrack, type Snippet } from 'svelte';
  import { MediaQuery } from 'svelte/reactivity';
  import Navigation from './Navigation.svelte';
  import Verweis from '../Verweis.svelte';
  import { gehe, type Ziel } from '../router';
  import { neuSuchen } from '../../suche/suchlauf.svelte';

  // `unten`: Mini-Player, schmal über der Navigation, breit unten im Inhalt neben der Rail.
  let { ziel, kinder, konto, unten }: { ziel: Ziel; kinder: Snippet; konto?: Snippet; unten?: Snippet } = $props();

  const breit = new MediaQuery('(min-width: 840px)');
  const ohneRahmen = $derived(
    ziel.seite === 'lesen' || ziel.seite === 'hoeren' || ziel.seite === 'anmelden',
  );

  /** So lange muss die Eingabe auf der Suchseite ruhen, bevor gesucht wird (wie `entprellung` der App). */
  const ENTPRELLUNG_MS = 400;

  // Das einzige Suchfeld (C12); die Suchseite zeigt nur die Ergebnisse.
  let suchtext = $state('');
  let feld: HTMLInputElement | undefined = $state();
  let uhr: ReturnType<typeof setTimeout> | undefined;
  const aufSuche = $derived(ziel.seite === 'suche');

  // Auf der Suchseite zeigt das Feld den aktuellen Suchtext (Leerzeichen beim Tippen bleiben stehen).
  // Ohne Suchtext bekommt es den Fokus, z. B. nach «Suchen» in der Navigation.
  $effect(() => {
    if (ziel.seite !== 'suche') return;
    const t = ziel.q ?? '';
    untrack(() => {
      if (suchtext.trim() !== t) suchtext = t;
      if (!t) feld?.focus();
    });
  });

  $effect(() => () => clearTimeout(uhr));

  /** Suchtext übernehmen. Auf der Suchseite ersetzend (Zurück führt nicht durch jede Eingabe). */
  function uebernehmen(neuLaden: boolean) {
    clearTimeout(uhr);
    const q = suchtext.trim();
    if (aufSuche && q === (ziel.seite === 'suche' ? (ziel.q ?? '') : '')) {
      if (neuLaden && q) neuSuchen();
      return;
    }
    gehe(q ? { seite: 'suche', q } : { seite: 'suche' }, undefined, aufSuche);
  }

  function eingabe() {
    clearTimeout(uhr);
    // Nur auf der Suchseite sucht das Feld schon beim Tippen; anderswo erst mit Enter.
    if (aufSuche) uhr = setTimeout(() => aufSuche && uebernehmen(false), ENTPRELLUNG_MS);
  }

  function taste(e: KeyboardEvent) {
    if (e.key !== 'Enter') return;
    e.preventDefault();
    uebernehmen(true);
  }
</script>

{#if ohneRahmen}
  {@render kinder()}
{:else}
  <div class={["rahmen", { breit: breit.current }]}>
    <header class="leiste">
      <Verweis ziel={{ seite: 'start' }} class="marke">
        {#snippet kinder()}Liber{/snippet}
      </Verweis>
      <input
        class="suche"
        type="search"
        aria-label="Suchen"
        placeholder="Bücher und Hörbücher suchen"
        enterkeyhint="search"
        bind:value={suchtext}
        bind:this={feld}
        oninput={eingabe}
        onkeydown={taste}
      />
      {#if konto}
        <div class="konto">{@render konto()}</div>
      {/if}
    </header>
    {#if breit.current}
      <Navigation lage="links" aktiv={ziel.seite} />
    {/if}
    <main class="inhalt">
      {@render kinder()}
      {#if unten && breit.current}<div class="unten-breit">{@render unten()}</div>{/if}
    </main>
    {#if !breit.current}
      <div class="fuss">
        {#if unten}<div class="unten-schmal">{@render unten()}</div>{/if}
        <Navigation lage="unten" aktiv={ziel.seite} />
      </div>
    {/if}
  </div>
{/if}

<style>
  .rahmen {
    display: grid;
    min-height: 100dvh;
    grid-template-columns: 1fr;
    grid-template-rows: auto 1fr auto;
    grid-template-areas: 'leiste' 'inhalt' 'navigation';
  }
  .rahmen.breit {
    grid-template-columns: auto 1fr;
    grid-template-rows: auto 1fr;
    grid-template-areas: 'leiste leiste' 'navigation inhalt';
  }
  .leiste {
    grid-area: leiste;
    position: sticky;
    top: 0;
    z-index: 1;
    display: flex;
    align-items: center;
    gap: 1rem;
    padding: 0.5rem 1rem;
    background: var(--surface);
  }
  .rahmen > :global(.navigation),
  .fuss {
    grid-area: navigation;
  }
  .fuss {
    position: sticky;
    bottom: 0;
  }
  .unten-schmal {
    padding: 0 0.5rem 0.5rem;
  }
  .unten-schmal:empty {
    display: none;
  }
  /* Breit: fest unten neben der Rail (5rem); der Inhalt bekommt darunter Platz. */
  .unten-breit {
    position: fixed;
    right: 1rem;
    bottom: 1rem;
    left: 6rem;
    z-index: 1;
  }
  .unten-breit:empty {
    display: none;
  }
  .inhalt:has(.unten-breit:not(:empty)) {
    padding-bottom: 6rem;
  }
  .rahmen.breit > :global(.navigation) {
    position: sticky;
    top: 4rem;
    align-self: start;
  }
  .inhalt {
    grid-area: inhalt;
    min-width: 0;
    padding: 1rem;
  }
  .leiste :global(.marke) {
    color: var(--primary);
    font-size: 1.375rem;
    font-weight: 600;
    text-decoration: none;
  }
  .suche {
    flex: 1;
    /* Ohne width/min-width 0 bestimmt die Mindestbreite des <input> die Leiste (390 px: Überlauf). */
    width: 0;
    min-width: 0;
    max-width: 40rem;
    height: 3rem;
    padding: 0 1.25rem;
    border: none;
    border-radius: 1.5rem;
    background: var(--surface-container);
    color: var(--on-surface);
    font: inherit;
  }
  .konto {
    margin-left: auto;
  }
  .suche::placeholder {
    color: var(--outline);
  }
  .suche:focus-visible {
    outline: 2px solid var(--primary);
  }
</style>
