<script lang="ts">
  import Rahmen from './lib/ui/Rahmen.svelte';
  import Leer from './seiten/Leer.svelte';
  import { route } from './lib/router';
</script>

<Rahmen ziel={route.ziel}>
  {#snippet kinder()}
    <Leer ziel={route.ziel} />
  {/snippet}
</Rahmen>
