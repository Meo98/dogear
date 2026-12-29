<script lang="ts">
  import Rahmen from './lib/ui/Rahmen.svelte';
  import KontoMenue from './lib/ui/KontoMenue.svelte';
  import Meldung from './lib/ui/Meldung.svelte';
  import Leer from './seiten/Leer.svelte';
  import Start from './seiten/Start.svelte';
  import Genres from './seiten/Genres.svelte';
  import Bibliothek from './seiten/Bibliothek.svelte';
  import Detail from './seiten/Detail.svelte';
  import Anmelden from './seiten/Anmelden.svelte';
  import Suche from './seiten/Suche.svelte';
  import FundDetail from './seiten/FundDetail.svelte';
  import Verlauf from './seiten/Verlauf.svelte';
  import Lesen from './seiten/Lesen.svelte';
  import Hoeren from './seiten/Hoeren.svelte';
  import Verwaltung from './seiten/Verwaltung.svelte';
  import Konto from './seiten/Konto.svelte';
  import MiniPlayer from './hoeren/MiniPlayer.svelte';
  import { spieler } from './hoeren/spieler.svelte';
  import AngeboteBlatt from './suche/AngeboteBlatt.svelte';
  import VorhandenDialog from './suche/VorhandenDialog.svelte';
  import { anforderer } from './suche/anforderer.svelte';
  import AbgleichBlatt from './verwaltung/AbgleichBlatt.svelte';
  import { abgleich } from './verwaltung/abgleich.svelte';
  import { untrack } from 'svelte';
  import { route } from './lib/router';
  import { pruefen, sitzung } from './lib/sitzung.svelte';

  // Beim Start die Sitzung prüfen; ohne gültige Sitzung geht es zu /anmelden.
  void pruefen();

  // Anderes Konto (oder abgemeldet): Anforder-Zustand der alten Sitzung vergessen. Ohne Anmeldung oder
  // nach einem Kontowechsel läuft auch keine Wiedergabe weiter (ohne Speichern: die alte Sitzung ist weg).
  let letzterBenutzer: string | null = null;
  $effect(() => {
    const benutzer = sitzung.benutzer;
    untrack(() => {
      anforderer.zuruecksetzen();
      abgleich.schliessen();
      if (benutzer === null || (letzterBenutzer !== null && benutzer !== letzterBenutzer)) void spieler.verwerfen();
      letzterBenutzer = benutzer;
    });
  });
</script>

{#if route.ziel.seite === 'anmelden'}
  <Anmelden />
{:else if sitzung.geprueft && sitzung.benutzer}
  <Rahmen ziel={route.ziel}>
    {#snippet kinder()}
      {#if route.ziel.seite === 'start'}
        <Start />
      {:else if route.ziel.seite === 'genres'}
        <Genres />
      {:else if route.ziel.seite === 'bibliothek'}
        <Bibliothek />
      {:else if route.ziel.seite === 'buch'}
        <Detail id={route.ziel.id} />
      {:else if route.ziel.seite === 'suche'}
        <Suche />
      {:else if route.ziel.seite === 'fund'}
        <FundDetail />
      {:else if route.ziel.seite === 'verlauf'}
        <Verlauf />
      {:else if route.ziel.seite === 'lesen'}
        {#key route.ziel.id}<Lesen id={route.ziel.id} />{/key}
      {:else if route.ziel.seite === 'hoeren'}
        {#key route.ziel.id}<Hoeren id={route.ziel.id} />{/key}
      {:else if route.ziel.seite === 'verwaltung'}
        <Verwaltung />
      {:else if route.ziel.seite === 'konto'}
        <Konto />
      {:else}
        <Leer ziel={route.ziel} />
      {/if}
    {/snippet}
    {#snippet konto()}
      <KontoMenue />
    {/snippet}
    {#snippet unten()}
      <MiniPlayer />
    {/snippet}
  </Rahmen>
  <AngeboteBlatt />
  <VorhandenDialog />
  <AbgleichBlatt />
{/if}

<Meldung />
