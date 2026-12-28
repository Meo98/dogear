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
  import { route } from './lib/router';
  import { pruefen, sitzung } from './lib/sitzung.svelte';

  // Beim Start die Sitzung prüfen; ohne gültige Sitzung geht es zu /anmelden.
  void pruefen();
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
      {:else}
        <Leer ziel={route.ziel} />
      {/if}
    {/snippet}
    {#snippet konto()}
      <KontoMenue />
    {/snippet}
  </Rahmen>
{/if}

<Meldung />
