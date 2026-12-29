<script lang="ts">
  // Konto-Menü in der Leiste: Lieblingsgenres, Konto (nur mit eigenen Konten), Verwaltung (nur mit Recht) und
  // Abmelden. Abmelden ruft `/api/web/abmelden`; unter eigenen Konten widerruft der Server dabei den Token.
  import Verweis from '../Verweis.svelte';
  import { abmelden, sitzung } from '../sitzung.svelte';
  import { irgendeinRecht, kann } from '../../verwaltung/rechte.svelte';
  import { FAEHIGKEIT } from '../api/modelle';

  let offen = $state(false);

  function taste(e: KeyboardEvent) {
    if (e.key === 'Escape') offen = false;
  }

  // Klick ausserhalb schliesst das Menü.
  let wurzel: HTMLElement | undefined = $state();
  function aussen(e: MouseEvent) {
    if (offen && wurzel && !wurzel.contains(e.target as Node)) offen = false;
  }
</script>

<svelte:window onclick={aussen} onkeydown={taste} />

<div class="konto-menue" bind:this={wurzel}>
  <button
    class="knopf"
    type="button"
    aria-haspopup="menu"
    aria-expanded={offen}
    aria-label="Konto"
    onclick={() => (offen = !offen)}
  >
    {(sitzung.benutzer ?? '?').slice(0, 1).toUpperCase()}
  </button>
  {#if offen}
    <div class="menue" role="menu">
      <p class="name">{sitzung.benutzer}</p>
      <Verweis ziel={{ seite: 'genres' }} role="menuitem" class="eintrag" onclick={() => (offen = false)}>
        {#snippet kinder()}Lieblingsgenres{/snippet}
      </Verweis>
      {#if kann(FAEHIGKEIT.KONTO)}
        <Verweis ziel={{ seite: 'konto' }} role="menuitem" class="eintrag" onclick={() => (offen = false)}>
          {#snippet kinder()}Konto{/snippet}
        </Verweis>
      {/if}
      {#if irgendeinRecht()}
        <Verweis ziel={{ seite: 'verwaltung' }} role="menuitem" class="eintrag" onclick={() => (offen = false)}>
          {#snippet kinder()}Verwaltung{/snippet}
        </Verweis>
      {/if}
      <button
        type="button"
        role="menuitem"
        class="eintrag"
        onclick={() => {
          offen = false;
          void abmelden();
        }}>Abmelden</button
      >
    </div>
  {/if}
</div>

<style>
  .konto-menue {
    position: relative;
  }
  .knopf {
    width: 2.5rem;
    height: 2.5rem;
    border: none;
    border-radius: 50%;
    background: var(--primary-container);
    color: var(--on-primary-container);
    font: inherit;
    font-weight: 600;
    cursor: pointer;
  }
  .knopf:focus-visible,
  .menue :global(.eintrag:focus-visible) {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .menue {
    position: absolute;
    right: 0;
    top: calc(100% + 0.25rem);
    z-index: 2;
    display: flex;
    flex-direction: column;
    min-width: 12rem;
    padding: 0.5rem 0;
    border-radius: 0.25rem;
    background: var(--surface-container);
    box-shadow: 0 2px 6px rgb(0 0 0 / 0.3);
  }
  .name {
    margin: 0;
    padding: 0.5rem 1rem;
    color: var(--outline);
    font-size: 0.875rem;
  }
  .menue :global(.eintrag) {
    display: block;
    width: 100%;
    padding: 0.75rem 1rem;
    border: none;
    background: none;
    color: var(--on-surface);
    font: inherit;
    text-align: left;
    text-decoration: none;
    cursor: pointer;
  }
</style>
