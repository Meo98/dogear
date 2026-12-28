<script lang="ts">
  // Blatt: schmal unten am Rand, ab 840 px rechts. Gleiches Verhalten wie Dialog (Fokus, Esc).
  import type { Snippet } from 'svelte';
  import { MediaQuery } from 'svelte/reactivity';
  import Dialog from './Dialog.svelte';

  let {
    offen,
    titel,
    schliessen,
    kinder,
    knoepfe,
  }: { offen: boolean; titel: string; schliessen: () => void; kinder: Snippet; knoepfe?: Snippet } = $props();

  const breit = new MediaQuery('(min-width: 840px)');
</script>

<Dialog {offen} {titel} {schliessen} {kinder} {knoepfe} lage={breit.current ? 'rechts' : 'unten'} />
