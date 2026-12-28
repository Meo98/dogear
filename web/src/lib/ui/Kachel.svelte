<script lang="ts">
  // Buch-Kachel: Cover mit Fortschritt, Titel (2 Zeilen), Autor, bei Hörbüchern die Restzeit. Klick → /buch/<id>.
  import Cover from './Cover.svelte';
  import Verweis from '../Verweis.svelte';
  import { api } from '../api/api';
  import type { BuchKurz } from '../api/modelle';
  import { restText } from '../format';

  let { buch }: { buch: BuchKurz } = $props();

  // Wie BuchKachel.kt: Restzeit nur bei angefangenen, nicht fertigen Hörbüchern.
  const rest = $derived(
    buch.format === 'HOERBUCH' &&
      buch.dauerSekunden != null &&
      buch.fortschritt != null &&
      buch.fortschritt > 0 &&
      buch.fortschritt < 1
      ? restText(buch.dauerSekunden, buch.fortschritt)
      : null,
  );
</script>

<Verweis ziel={{ seite: 'buch', id: buch.id }} class="kachel">
  {#snippet kinder()}
    <Cover src={api.coverUrl(buch.id)} titel={buch.titel} anteil={buch.fortschritt} />
    <span class="kachel-titel">{buch.titel}</span>
    {#if buch.autor}<span class="kachel-klein">{buch.autor}</span>{/if}
    {#if rest}<span class="kachel-klein">{rest}</span>{/if}
  {/snippet}
</Verweis>
