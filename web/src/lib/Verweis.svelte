<script lang="ts">
  // Link auf ein Ziel: echter <a href> (Neuer Tab, Kopieren), normaler Klick bleibt in der SPA.
  import type { Snippet } from 'svelte';
  import type { HTMLAnchorAttributes } from 'svelte/elements';
  import { gehe, pfadVon, type Ziel } from './router';

  let {
    ziel,
    kinder,
    ...rest
  }: { ziel: Ziel; kinder: Snippet } & Omit<HTMLAnchorAttributes, 'href'> = $props();

  function klick(e: MouseEvent) {
    if (e.defaultPrevented || e.button !== 0) return;
    if (e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    gehe(ziel);
  }
</script>

<a {...rest} href={pfadVon(ziel)} onclick={klick}>{@render kinder()}</a>
