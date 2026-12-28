<script lang="ts" module>
  // Snackbar: `meldung(text)` von überall aufrufen; die Meldung steht 4 s (eine neue ersetzt die alte).
  const DAUER_MS = 4000;

  let aktuell = $state<{ text: string; nr: number } | null>(null);
  let uhr: ReturnType<typeof setTimeout> | undefined;
  let zaehler = 0;

  export function meldung(text: string) {
    clearTimeout(uhr);
    aktuell = { text, nr: ++zaehler };
    uhr = setTimeout(() => (aktuell = null), DAUER_MS);
  }
</script>

<div class="ort" role="status" aria-live="polite">
  {#if aktuell}
    {#key aktuell.nr}<div class="meldung">{aktuell.text}</div>{/key}
  {/if}
</div>

<style>
  .ort {
    position: fixed;
    inset: auto 0 calc(5rem + env(safe-area-inset-bottom)) 0;
    z-index: 20;
    display: flex;
    justify-content: center;
    padding: 0 1rem;
    pointer-events: none;
  }
  .meldung {
    max-width: 36rem;
    padding: 0.875rem 1rem;
    border-radius: 0.25rem;
    background: var(--on-surface);
    color: var(--surface);
    box-shadow: 0 2px 6px rgb(0 0 0 / 0.3);
    pointer-events: auto;
  }
  @media (min-width: 840px) {
    .ort {
      bottom: 1.5rem;
    }
  }
</style>
