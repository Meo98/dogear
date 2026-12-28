<script lang="ts">
  // Cover-Raster für Bibliothek und Listen (Spalten passen sich der Breite an).
  import type { Snippet } from 'svelte';

  let { kinder }: { kinder: Snippet } = $props();
</script>

<div class="raster">{@render kinder()}</div>
