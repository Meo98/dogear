<script lang="ts">
  // Cover 2:3 mit Fortschrittsbalken (wenn begonnen). Ohne Bild oder wenn es nicht lädt: Titel auf --primary-container.
  let { src, titel, anteil = null }: { src: string | null; titel: string; anteil?: number | null } = $props();

  let kaputt = $state(false);
  // Neue Quelle, neuer Versuch.
  $effect(() => {
    void src;
    kaputt = false;
  });
</script>

<div class="cover">
  {#if src && !kaputt}
    <img loading="lazy" {src} alt="" onerror={() => (kaputt = true)} />
  {:else}
    <div class="ersatz" aria-hidden="true">{titel}</div>
  {/if}
  {#if anteil != null && anteil > 0}
    <div
      class="balken"
      role="progressbar"
      aria-label="Fortschritt"
      aria-valuemin="0"
      aria-valuemax="100"
      aria-valuenow={Math.round(Math.min(1, anteil) * 100)}
    >
      <div style:width="{Math.min(1, anteil) * 100}%"></div>
    </div>
  {/if}
</div>

<style>
  .cover {
    position: relative;
    aspect-ratio: 2 / 3;
    overflow: hidden;
    border-radius: 0.5rem;
    background: var(--primary-container);
  }
  img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .ersatz {
    display: flex;
    align-items: center;
    justify-content: center;
    height: 100%;
    padding: 0.5rem;
    overflow: hidden;
    color: var(--on-primary-container);
    font-size: 0.875rem;
    font-weight: 500;
    text-align: center;
    overflow-wrap: anywhere;
  }
  .balken {
    position: absolute;
    inset: auto 0 0 0;
    height: 4px;
    background: var(--primary-container);
  }
  .balken > div {
    height: 100%;
    background: var(--primary);
  }
</style>
