<script lang="ts">
  // Modaler Dialog auf <dialog>: Fokus bleibt im Dialog, Esc und Klick auf den Hintergrund schliessen.
  // `lage` nutzt Blatt.svelte für das Blatt unten bzw. rechts.
  import { onDestroy, type Snippet } from 'svelte';

  let {
    offen,
    titel,
    schliessen,
    kinder,
    knoepfe,
    lage = 'mitte',
  }: {
    offen: boolean;
    titel: string;
    schliessen: () => void;
    kinder: Snippet;
    knoepfe?: Snippet;
    lage?: 'mitte' | 'unten' | 'rechts';
  } = $props();

  const id = $props.id();
  let el: HTMLDialogElement | undefined = $state();
  let vorher: HTMLElement | null = null;

  const FOKUSSIERBAR =
    'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';
  const fokussierbare = () => (el ? [...el.querySelectorAll<HTMLElement>(FOKUSSIERBAR)] : []);

  $effect(() => {
    const d = el;
    if (!d) return;
    if (offen && !d.open) {
      vorher = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      if (typeof d.showModal === 'function') d.showModal();
      else d.setAttribute('open', '');
      (fokussierbare()[0] ?? d).focus();
    } else if (!offen && d.open) {
      if (typeof d.close === 'function') d.close();
      else d.removeAttribute('open');
      vorher?.focus();
      vorher = null;
    }
  });

  // Verschwindet der Dialog offen (Seite gewechselt), geht der Fokus trotzdem zurück.
  onDestroy(() => {
    const ziel = vorher;
    vorher = null;
    if (ziel?.isConnected) ziel.focus();
  });

  function taste(e: KeyboardEvent) {
    if (e.key === 'Escape') {
      e.preventDefault();
      schliessen();
      return;
    }
    if (e.key !== 'Tab') return;
    // Fokus im Kreis halten (zusätzlich zur Sperre von showModal).
    const liste = fokussierbare();
    if (liste.length === 0) {
      e.preventDefault();
      return;
    }
    const erstes = liste[0];
    const letztes = liste[liste.length - 1];
    if (e.shiftKey && document.activeElement === erstes) {
      e.preventDefault();
      letztes.focus();
    } else if (!e.shiftKey && document.activeElement === letztes) {
      e.preventDefault();
      erstes.focus();
    }
  }

  function abbrechen(e: Event) {
    // Esc über das Browser-Ereignis: der Zustand gehört dem Aufrufer.
    e.preventDefault();
    if (offen) schliessen();
  }
</script>

<!-- svelte-ignore a11y_no_noninteractive_element_interactions -->
<dialog
  bind:this={el}
  class={['dialog', lage]}
  aria-labelledby="{id}-titel"
  tabindex="-1"
  onkeydown={taste}
  oncancel={abbrechen}
  onclick={(e) => {
    // Klick auf den Hintergrund (das <dialog> selbst, nicht sein Inhalt).
    if (e.target === el) schliessen();
  }}
>
  {#if offen}
    <div class="innen">
      <h2 id="{id}-titel">{titel}</h2>
      <div class="inhalt">{@render kinder()}</div>
      {#if knoepfe}<div class="knoepfe">{@render knoepfe()}</div>{/if}
    </div>
  {/if}
</dialog>

<style>
  .dialog {
    padding: 0;
    border: none;
    border-radius: 1.75rem;
    background: var(--surface-container);
    color: var(--on-surface);
    width: min(calc(100% - 2rem), 35rem);
    max-height: calc(100dvh - 2rem);
  }
  .dialog::backdrop {
    background: rgb(0 0 0 / 0.4);
  }
  .innen {
    display: flex;
    flex-direction: column;
    gap: 1rem;
    padding: 1.5rem;
  }
  h2 {
    margin: 0;
    font-size: 1.5rem;
    font-weight: 400;
  }
  .inhalt {
    overflow: auto;
  }
  .knoepfe {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 0.5rem;
  }
  /* Blatt unten (schmal). */
  .dialog.unten {
    width: 100%;
    max-width: 40rem;
    max-height: 85dvh;
    margin: auto auto 0;
    border-radius: 1.75rem 1.75rem 0 0;
  }
  /* Blatt rechts (ab 840 px). */
  .dialog.rechts {
    width: min(100%, 26rem);
    height: 100dvh;
    max-height: 100dvh;
    margin: 0 0 0 auto;
    border-radius: 1rem 0 0 1rem;
  }
</style>
