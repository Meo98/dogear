<script lang="ts">
  // Suche wie SucheScreen.kt/SucheViewModel.kt: Feld «Titel, Autor oder Reihe», darunter die eigene
  // Bibliothek und die Funde aus den Quellen. Der Suchtext steht als ?q= in der URL (Zurück, Neuladen, Links).
  import { untrack } from 'svelte';
  import Kachel from '../lib/ui/Kachel.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import Reihe from '../lib/ui/Reihe.svelte';
  import FundZeile from '../suche/FundZeile.svelte';
  import { api } from '../lib/api/api';
  import type { Suchergebnis } from '../lib/api/modelle';
  import { gehe, route } from '../lib/router';

  /** So lange muss die Eingabe ruhen, bevor gesucht wird (wie `entprellung` in der App). */
  const ENTPRELLUNG_MS = 400;

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; e: Suchergebnis };

  const q = $derived(route.ziel.seite === 'suche' ? (route.ziel.q ?? '') : '');

  let text = $state('');
  /** null = noch nichts gesucht (leeres Feld). */
  let zustand = $state<Zustand | null>(null);
  let auftrag = 0;
  let uhr: ReturnType<typeof setTimeout> | undefined;

  async function suchen(t: string) {
    const nr = ++auftrag;
    if (!t) {
      zustand = null;
      return;
    }
    zustand = { art: 'laedt' };
    try {
      const e = await api.suche(t);
      if (nr === auftrag) zustand = { art: 'fertig', e };
    } catch (e) {
      if (nr === auftrag) zustand = { art: 'fehler', text: e instanceof Error ? e.message : 'Suche fehlgeschlagen' };
    }
  }

  // Die URL bestimmt die Suche: neues q → Feld nachführen und suchen.
  $effect(() => {
    const t = q;
    // Nur q ist Abhängigkeit; das Feld selbst löst keine Suche aus (das macht die Entprellung).
    untrack(() => {
      if (text.trim() !== t) text = t;
      void suchen(t);
    });
  });

  $effect(() => () => clearTimeout(uhr));

  /** Suchtext in die URL (replace: Zurück führt nicht durch jeden Tastendruck). */
  function uebernehmen() {
    clearTimeout(uhr);
    const t = text.trim();
    if (t === q) return;
    gehe(t ? { seite: 'suche', q: t } : { seite: 'suche' }, undefined, true);
  }

  function eingabe() {
    clearTimeout(uhr);
    uhr = setTimeout(uebernehmen, ENTPRELLUNG_MS);
  }

  function taste(e: KeyboardEvent) {
    if (e.key !== 'Enter') return;
    e.preventDefault();
    uebernehmen();
  }
</script>

<div class="suche">
  <input
    class="feld"
    type="search"
    aria-label="Titel, Autor oder Reihe"
    placeholder="Titel, Autor oder Reihe"
    enterkeyhint="search"
    bind:value={text}
    oninput={eingabe}
    onkeydown={taste}
  />

  {#if zustand?.art === 'laedt'}
    <Laden />
  {:else if zustand?.art === 'fehler'}
    <Laden fehler={zustand.text} nochmals={() => void suchen(q)} />
  {:else if zustand?.art === 'fertig'}
    {@render treffer(zustand.e)}
  {/if}
</div>

{#snippet treffer(e: Suchergebnis)}
  {#if e.bibliothek.length > 0}
    <Reihe titel="In deiner Bibliothek">
      {#snippet kinder()}
        {#each e.bibliothek as buch (buch.id)}<div class="kachel-ort"><Kachel {buch} /></div>{/each}
      {/snippet}
    </Reihe>
  {/if}
  <section class="quellen">
    <h2>Aus deinen Quellen</h2>
    {#if e.quellenHinweis}
      <p class="hinweis">{e.quellenHinweis}</p>
    {:else if e.quellen.length === 0}
      <p>Keine Treffer in den Quellen.</p>
    {/if}
    {#each e.quellen as fund (fund.quelleId)}<FundZeile {fund} />{/each}
  </section>
{/snippet}

<style>
  .suche {
    display: flex;
    flex-direction: column;
    gap: 1rem;
    max-width: 60rem;
    margin: 0 auto;
  }
  .feld {
    width: 100%;
    height: 3.5rem;
    padding: 0 1rem;
    border: 1px solid var(--outline);
    border-radius: 0.25rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
  }
  .feld:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: -1px;
  }
  .kachel-ort {
    flex: 0 0 110px;
    width: 110px;
  }
  .quellen {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
  }
  h2 {
    margin: 0;
    font-size: 1rem;
    font-weight: 500;
  }
  p {
    margin: 0;
  }
  .hinweis {
    color: var(--error);
  }
</style>
