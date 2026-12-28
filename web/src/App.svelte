<script lang="ts">
  import Rahmen from './lib/ui/Rahmen.svelte';
  import KontoMenue from './lib/ui/KontoMenue.svelte';
  import Leer from './seiten/Leer.svelte';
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
      <Leer ziel={route.ziel} />
    {/snippet}
    {#snippet konto()}
      <KontoMenue />
    {/snippet}
  </Rahmen>
{/if}
