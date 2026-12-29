<script lang="ts">
  // Verwaltung: Scan, fehlende und doppelte Einträge, Titel aus Dateinamen; unter eigenen Konten dazu Ignorierliste
  // und Benutzerverwaltung (nur wenn der Server die Fähigkeit meldet). Jeder Abschnitt nur mit seinem Recht;
  // der Server prüft jede Aktion trotzdem mit den Rechten des Kontos.
  import Cover from '../lib/ui/Cover.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import Verweis from '../lib/Verweis.svelte';
  import EntfernenDialog from '../verwaltung/EntfernenDialog.svelte';
  import Ignoriert from '../verwaltung/Ignoriert.svelte';
  import Konten from '../verwaltung/Konten.svelte';
  import { abgleichStarten } from '../verwaltung/abgleich.svelte';
  import { absLink, aktionsFehler, irgendeinRecht, kann, rechteLaden, verwaltung } from '../verwaltung/rechte.svelte';
  import { api } from '../lib/api/api';
  import { FAEHIGKEIT, type EntfernGrund, type VerwaltungsEintrag, type VerwaltungUebersicht } from '../lib/api/modelle';

  const SCAN_GESTARTET = 'Scan gestartet – neue und fehlende Bücher erscheinen nach einigen Minuten.';
  const SCAN_LAEUFT = 'Scan läuft – Liste in ein paar Sekunden neu laden';
  const RECHTE_FEHLER = 'Rechte konnten nicht geladen werden';

  let uebersicht = $state<VerwaltungUebersicht | null>(null);
  let ladeFehler = $state<string | null>(null);
  /** Rechte beim Öffnen frisch geholt; vorher weder Liste noch Hinweis «Keine Berechtigung». */
  let rechteDa = $state(false);
  /** Rechte wegen Netz/5xx unbekannt: «Nochmals» statt «Keine Berechtigung». */
  let rechteFehler = $state(false);
  let scannt = $state(false);
  /** Nach einem angestossenen Scan: Hinweis mit «Neu laden», bis die Liste neu geladen wurde. */
  let scanGestartet = $state(false);

  let entfernen = $state<VerwaltungsEintrag | null>(null);
  let grund = $state<EntfernGrund>('FEHLT');

  const r = $derived(verwaltung.rechte);
  const zeigtEntfernbare = $derived(r.admin || r.loeschen);
  const zeigtDateinamen = $derived(r.admin || r.aendern);
  const zeigtIgnoriert = $derived(kann(FAEHIGKEIT.IGNORIERLISTE) && (r.admin || r.loeschen));
  const zeigtKonten = $derived(r.admin && kann(FAEHIGKEIT.KONTEN));
  /** Zählt entfernte Einträge: die Ignorierliste lädt danach neu (der Eintrag steht jetzt dort). */
  let entfernt = $state(0);
  const absZiel = $derived(absLink());

  /** Zählt Ladeläufe: eine überholte Antwort ersetzt keine neuere. */
  let auftrag = 0;

  async function laden() {
    const nr = ++auftrag;
    ladeFehler = null;
    scanGestartet = false;
    try {
      const u = await api.uebersicht();
      if (nr === auftrag) uebersicht = u;
    } catch (e) {
      if (nr === auftrag) ladeFehler = aktionsFehler(e, 'Laden fehlgeschlagen');
    }
  }

  async function oeffnen() {
    rechteDa = false;
    rechteFehler = false;
    const geladen = await rechteLaden();
    rechteFehler = !geladen;
    rechteDa = true;
    if (geladen && irgendeinRecht()) await laden();
  }

  async function scannen() {
    if (scannt) return;
    scannt = true;
    try {
      await api.scan();
      meldung(SCAN_GESTARTET);
      scanGestartet = true;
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
        <button type="button" class="knopf text" onclick={() => void abgleichStarten(e.buch, () => void laden())}
          >Abgleichen</button
        >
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
  {:else if rechteFehler}
    <Laden fehler={RECHTE_FEHLER} nochmals={() => void oeffnen()} />
  {:else if !irgendeinRecht()}
    <p class="hinweis">Keine Berechtigung</p>
  {:else}
    {#if r.admin}
      <section>
        <h2>Bibliothek scannen</h2>
        <button type="button" class="knopf" disabled={scannt} onclick={() => void scannen()}>Jetzt scannen</button>
        {#if scanGestartet}
          <p class="scan-hinweis" role="status">
            {SCAN_LAEUFT}
            <button type="button" class="knopf text" onclick={() => void laden()}>Neu laden</button>
          </p>
        {/if}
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
            <!-- Schlüssel: erste Buch-ID der Gruppe, damit nach dem Entfernen keine Gruppe den Platz einer anderen erbt. -->
            {#each uebersicht.doppelt as gruppe (gruppe[0]?.buch.id)}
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

    {#if zeigtIgnoriert}
      {#key entfernt}<Ignoriert />{/key}
    {/if}
    {#if zeigtKonten}
      <Konten />
    {/if}
  {/if}
</section>

<EntfernenDialog
  bind:eintrag={entfernen}
  {grund}
  onEntfernt={() => {
    entfernt++;
    void laden();
  }}
/>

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
  .scan-hinweis {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.5rem;
    margin: 0.75rem 0 0;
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
