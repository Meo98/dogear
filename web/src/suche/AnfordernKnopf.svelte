<script lang="ts">
  // Anfordern-Knopf wie AnfordernKnopf.kt, von Trefferliste und Fund-Detail geteilt. Läuft die Anforderung,
  // dreht ein Kreis; ist sie erledigt, steht «Angefordert». In beiden Fällen ist er gesperrt.
  import type { Art, Fund } from '../lib/api/modelle';
  import { anforderer, anforderSchluessel } from './anforderer.svelte';

  let { fund, art }: { fund: Fund; art: Art } = $props();

  const schluessel = $derived(anforderSchluessel(fund, art));
  const laeuft = $derived(anforderer.anfordernd.has(schluessel));
  const erledigt = $derived(anforderer.angefordert.has(schluessel));
  const text = $derived(art === 'BUCH' ? 'Buch anfordern' : 'Hörbuch anfordern');
</script>

<button
  type="button"
  class={['knopf', 'anfordern', { umriss: art !== 'BUCH' }]}
  disabled={laeuft || erledigt}
  aria-busy={laeuft}
  onclick={() => void anforderer.anfordern(fund, art)}
>
  {#if laeuft}<span class="kreis" aria-hidden="true"></span>{:else if !erledigt}<span aria-hidden="true">+</span>{/if}
  <span class="text">{erledigt ? 'Angefordert' : text}</span>
</button>

<style>
  .anfordern {
    width: 100%;
    padding: 0 0.5rem;
    gap: 0.25rem;
  }
  /* Hörbuch: umrandet wie OutlinedButton in der App. */
  .umriss {
    border: 1px solid var(--outline);
    background: transparent;
    color: var(--primary);
  }
  .text {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  .kreis {
    width: 1rem;
    height: 1rem;
    border: 2px solid currentColor;
    border-top-color: transparent;
    border-radius: 50%;
    animation: drehen 1s linear infinite;
  }
  @keyframes drehen {
    to {
      transform: rotate(360deg);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .kreis {
      animation-duration: 3s;
    }
  }
</style>
