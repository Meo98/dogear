<script lang="ts">
  // Ladeanzeige; mit `fehler` stattdessen die Meldung und «Nochmals» (wie FehlerAnzeige in der App).
  let { fehler = null, nochmals }: { fehler?: string | null; nochmals?: () => void } = $props();
</script>

<div class="laden">
  {#if fehler != null}
    <p class="fehler" role="alert">{fehler}</p>
    {#if nochmals}<button type="button" class="knopf" onclick={nochmals}>Nochmals</button>{/if}
  {:else}
    <div class="kreis" role="status" aria-label="Lädt"></div>
  {/if}
</div>

<style>
  .laden {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 0.75rem;
    min-height: 12rem;
    padding: 1.5rem;
    text-align: center;
  }
  .fehler {
    margin: 0;
    color: var(--error);
  }
  .kreis {
    width: 2.5rem;
    height: 2.5rem;
    border: 4px solid var(--primary-container);
    border-top-color: var(--primary);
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
