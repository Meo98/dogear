<script lang="ts">
  // Kachel eines Suchfunds: Cover, Titel (2 Zeilen), erster Autor. Tipp öffnet die Fund-Seite.
  import Cover from './Cover.svelte';
  import { gehe } from '../router';
  import type { Fund } from '../api/modelle';

  let { fund }: { fund: Fund } = $props();
</script>

<button type="button" class="kachel" onclick={() => gehe({ seite: 'fund' }, fund)}>
  <Cover src={fund.coverUrl} titel={fund.titel} />
  <span class="kachel-titel">{fund.titel}</span>
  {#if fund.autoren.length > 0}<span class="kachel-klein">{fund.autoren[0]}</span>{/if}
</button>
