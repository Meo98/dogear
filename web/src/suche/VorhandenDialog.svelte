<script lang="ts">
  // 409 beim Anfordern: das Buch liegt schon da (VorhandenDialog in SucheScreen.kt). Einmal in App.svelte.
  import Dialog from '../lib/ui/Dialog.svelte';
  import { gehe } from '../lib/router';
  import { anforderer } from './anforderer.svelte';

  const d = $derived(anforderer.schonVorhanden);

  function oeffnen() {
    const v = anforderer.schonVorhanden;
    if (!v) return;
    anforderer.vorhandenSchliessen();
    gehe({ seite: 'buch', id: v.buchId });
  }
</script>

<Dialog offen={d != null} titel="Schon in deiner Bibliothek" schliessen={() => anforderer.vorhandenSchliessen()}>
  {#snippet kinder()}
    <p class="text">«{d?.fund.titel}» liegt schon in deiner Bibliothek. Öffnen oder trotzdem anfordern?</p>
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => void anforderer.trotzdemAnfordern()}
      >Trotzdem anfordern</button
    >
    <button type="button" class="knopf text" onclick={oeffnen}>Öffnen</button>
  {/snippet}
</Dialog>

<style>
  .text {
    margin: 0;
  }
</style>
