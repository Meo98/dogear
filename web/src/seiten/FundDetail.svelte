<script lang="ts">
  // Fund-Detail wie FundDetailScreen.kt: der Fund kommt aus history.state (kein Server-Aufruf beim Öffnen).
  // Nach Neuladen ohne Zustand geht es zur Suche.
  import Cover from '../lib/ui/Cover.svelte';
  import AnfordernKnopf from '../suche/AnfordernKnopf.svelte';
  import type { Fund } from '../lib/api/modelle';
  import { gehe, route } from '../lib/router';
  import { ohneHtml } from '../lib/text';
  import { anforderer } from '../suche/anforderer.svelte';

  /** Nur ein Objekt mit den Pflichtfeldern gilt als Fund (history.state kann alles sein). */
  function alsFund(z: unknown): Fund | null {
    if (typeof z !== 'object' || z === null) return null;
    const f = z as Partial<Fund>;
    return typeof f.quelleId === 'string' && typeof f.titel === 'string' && Array.isArray(f.autoren)
      ? (f as Fund)
      : null;
  }

  const fund = $derived(alsFund(route.zustand));

  $effect(() => {
    if (!fund && route.ziel.seite === 'fund') gehe({ seite: 'suche' }, undefined, true);
  });

  /** «2.0» wird «2», «1.5» bleibt «1.5». */
  const nummer = (n: number) => String(n);

  const zeile = $derived.by(() => {
    if (!fund) return '';
    const reihe = fund.reihe ? (fund.reihenNummer != null ? `${fund.reihe} · Band ${nummer(fund.reihenNummer)}` : fund.reihe) : null;
    return [reihe, fund.jahr?.toString()].filter((t) => t).join(' · ');
  });
  const beschreibung = $derived(fund?.beschreibung ? ohneHtml(fund.beschreibung) : '');
</script>

{#if fund}
  <article class="fund">
    <div class="cover"><Cover src={fund.coverUrl} titel={fund.titel} /></div>
    <div class="angaben">
      <h1>{fund.titel}</h1>
      {#if fund.autoren.length > 0}<p class="autor">{fund.autoren.join(', ')}</p>{/if}
      {#if zeile}<p>{zeile}</p>{/if}
      {#if beschreibung}<p class="beschreibung">{beschreibung}</p>{/if}
      <div class="knoepfe">
        <AnfordernKnopf {fund} art="BUCH" />
        <AnfordernKnopf {fund} art="HOERBUCH" />
        <button type="button" class="knopf text" onclick={() => void anforderer.blattOeffnen(fund)}
          >Andere Version</button
        >
      </div>
    </div>
  </article>
{/if}

<style>
  .fund {
    display: grid;
    grid-template-columns: 1fr;
    gap: 1rem;
    max-width: 60rem;
    margin: 0 auto;
  }
  .cover {
    justify-self: center;
    width: 200px;
  }
  .angaben {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    min-width: 0;
  }
  /* Ab 840 px: Cover links, Angaben rechts (wie das Buch-Detail). */
  @media (min-width: 840px) {
    .fund {
      grid-template-columns: 300px 1fr;
      column-gap: 2rem;
    }
    .cover {
      justify-self: stretch;
      width: 300px;
    }
  }
  h1 {
    margin: 0;
    font-size: 1.5rem;
    font-weight: 400;
  }
  p {
    margin: 0;
  }
  .autor {
    font-weight: 500;
  }
  .beschreibung {
    white-space: pre-line;
    font-size: 0.875rem;
  }
  .knoepfe {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    max-width: 24rem;
    margin-top: 0.5rem;
  }
</style>
