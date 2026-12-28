<script lang="ts">
  // Verwaltung: Scan, fehlende und doppelte Einträge, Titel aus Dateinamen. Jeder Abschnitt nur mit seinem Recht;
  // der Server prüft jede Aktion trotzdem mit den ABS-Rechten des Kontos.
  import Cover from '../lib/ui/Cover.svelte';
  import Dialog from '../lib/ui/Dialog.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import Verweis from '../lib/Verweis.svelte';
  import EntfernenDialog from '../verwaltung/EntfernenDialog.svelte';
  import { absLink, aktionsFehler, irgendeinRecht, rechteLaden, verwaltung } from '../verwaltung/rechte.svelte';
  import { api } from '../lib/api/api';
  import type { EntfernGrund, VerwaltungsEintrag, VerwaltungUebersicht } from '../lib/api/modelle';

  const SCAN_GESTARTET = 'Scan gestartet – neue und fehlende Bücher erscheinen nach einigen Minuten.';

  let uebersicht = $state<VerwaltungUebersicht | null>(null);
  let ladeFehler = $state<string | null>(null);
  /** Rechte beim Öffnen frisch geholt; vorher weder Liste noch Hinweis «Keine Berechtigung». */
  let rechteDa = $state(false);
  let scannt = $state(false);

  let entfernen = $state<VerwaltungsEintrag | null>(null);
  let grund = $state<EntfernGrund>('FEHLT');
  /** Platzhalter, bis das Abgleich-Blatt (Task 11) da ist. */
  let abgleich = $state<VerwaltungsEintrag | null>(null);

  const r = $derived(verwaltung.rechte);
  const zeigtEntfernbare = $derived(r.admin || r.loeschen);
  const zeigtDateinamen = $derived(r.admin || r.aendern);
  const absZiel = $derived(absLink());

  /** Zählt Ladeläufe: eine überholte Antwort ersetzt keine neuere. */
  let auftrag = 0;

  async function laden() {
    const nr = ++auftrag;
    ladeFehler = null;
    try {
      const u = await api.uebersicht();
      if (nr === auftrag) uebersicht = u;
    } catch (e) {
      if (nr === auftrag) ladeFehler = aktionsFehler(e, 'Laden fehlgeschlagen');
    }
  }

  async function oeffnen() {
    await rechteLaden();
    rechteDa = true;
    if (irgendeinRecht()) await laden();
  }

  async function scannen() {
    if (scannt) return;
    scannt = true;
    try {
      await api.scan();
      meldung(SCAN_GESTARTET);
    } catch (e) {
      meldung(aktionsFehler(e, 'Scan fehlgeschlagen'));
    } finally {
      scannt = false;
    }
  }

  function fragen(e: VerwaltungsEintrag, g: EntfernGrund) {
    grund = g;
    entfernen = e;
  }

  void oeffnen();
</script>

{#snippet zeile(e: VerwaltungsEintrag, g: EntfernGrund | null)}
  <li class="zeile">
    <div class="bild"><Cover src={api.coverUrl(e.buch.id)} titel={e.buch.titel} /></div>
    <div class="text">
      <Verweis ziel={{ seite: 'buch', id: e.buch.id }} class="titel">
        {#snippet kinder()}{e.buch.titel}{/snippet}
      </Verweis>
      {#if e.buch.autor}<span class="autor">{e.buch.autor}</span>{/if}
      <span class="pfad">{e.pfad}</span>
    </div>
    <div class="aktion">
      {#if g != null && r.loeschen}
        <button type="button" class="knopf text" onclick={() => fragen(e, g)}>Eintrag entfernen</button>
      {:else if g == null && r.aendern}
        <button type="button" class="knopf text" onclick={() => (abgleich = e)}>Abgleichen</button>
      {/if}
    </div>
  </li>
{/snippet}

<section class="verwaltung">
  <div class="kopf">
    <h1>Verwaltung</h1>
    {#if absZiel}
      <a class="knopf text" href={absZiel} target="_blank" rel="noopener noreferrer">In Audiobookshelf öffnen</a>
    {/if}
  </div>

  {#if !rechteDa}
    <Laden />
  {:else if !irgendeinRecht()}
    <p class="hinweis">Keine Berechtigung</p>
  {:else}
    {#if r.admin}
      <section>
        <h2>Bibliothek scannen</h2>
        <button type="button" class="knopf" disabled={scannt} onclick={() => void scannen()}>Jetzt scannen</button>
      </section>
    {/if}

    {#if uebersicht == null}
      <Laden fehler={ladeFehler} nochmals={laden} />
    {:else}
      {#if zeigtEntfernbare}
        <section>
          <h2>Fehlende Einträge</h2>
          {#if uebersicht.fehlend.length === 0}
            <p class="leer">Keine fehlenden Einträge</p>
          {:else}
            <ul class="liste">
              {#each uebersicht.fehlend as e (e.buch.id)}{@render zeile(e, 'FEHLT')}{/each}
            </ul>
          {/if}
        </section>
        <section>
          <h2>Doppelte Einträge</h2>
          {#if uebersicht.doppelt.length === 0}
            <p class="leer">Keine doppelten Einträge</p>
          {:else}
            {#each uebersicht.doppelt as gruppe, i (i)}
              <ul class="liste gruppe">
                {#each gruppe as e (e.buch.id)}{@render zeile(e, 'DOPPELT')}{/each}
              </ul>
            {/each}
          {/if}
        </section>
      {/if}
      {#if zeigtDateinamen}
        <section>
          <h2>Titel aus Dateinamen</h2>
          {#if uebersicht.dateinamenTitel.length === 0}
            <p class="leer">Alle Titel sehen gut aus</p>
          {:else}
            <ul class="liste">
              {#each uebersicht.dateinamenTitel as e (e.buch.id)}{@render zeile(e, null)}{/each}
            </ul>
          {/if}
        </section>
      {/if}
    {/if}
  {/if}
</section>

<EntfernenDialog bind:eintrag={entfernen} {grund} onEntfernt={() => void laden()} />

<Dialog offen={abgleich != null} titel="Metadaten abgleichen" schliessen={() => (abgleich = null)}>
  {#snippet kinder()}
    <p>Der Abgleich folgt in Kürze.</p>
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => (abgleich = null)}>Schliessen</button>
  {/snippet}
</Dialog>

<style>
  .verwaltung {
    display: flex;
    flex-direction: column;
    gap: 1.5rem;
    max-width: 50rem;
    padding: 1rem;
  }
  .kopf {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 0.5rem;
  }
  h1 {
    margin: 0;
  }
  h2 {
    margin: 0 0 0.75rem;
    font-size: 1.125rem;
    font-weight: 500;
  }
  .kopf a {
    text-decoration: none;
  }
  .hinweis,
  .leer {
    margin: 0;
    color: var(--outline);
  }
  .liste {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
    margin: 0;
    padding: 0;
    list-style: none;
  }
  .gruppe + .gruppe {
    margin-top: 1rem;
    padding-top: 1rem;
    border-top: 1px solid var(--outline);
  }
  .zeile {
    display: flex;
    align-items: center;
    gap: 0.75rem;
  }
  .bild {
    flex: none;
    width: 3rem;
  }
  .text {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-width: 0;
  }
  .text :global(.titel) {
    color: var(--on-surface);
    font-weight: 500;
    text-decoration: none;
    overflow-wrap: anywhere;
  }
  .text :global(.titel:hover) {
    text-decoration: underline;
  }
  .autor {
    font-size: 0.875rem;
  }
  .pfad {
    color: var(--outline);
    font-size: 0.75rem;
    overflow-wrap: anywhere;
  }
  .aktion {
    flex: none;
  }
</style>
