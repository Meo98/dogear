<script lang="ts">
  // Ignorierliste (nur unter eigenen Konten, Fähigkeit `ignorierliste`, Recht admin oder löschen): entfernte
  // Einträge, die der Scan übergeht. «Zurücknehmen» löscht den Eintrag; der Server stösst danach einen Scan an.
  import Laden from '../lib/ui/Laden.svelte';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import { api } from '../lib/api/api';
  import type { IgnoriertInfo } from '../lib/api/modelle';
  import { datum } from '../lib/format';
  import { aktionsFehler } from './rechte.svelte';

  const GRUND: Record<string, string> = { fehlt: 'Fehlte', doppelt: 'Doppelt' };
  const ART: Record<string, string> = { buecher: 'Bücher', hoerbuecher: 'Hörbücher' };

  let liste = $state<IgnoriertInfo[] | null>(null);
  let ladeFehler = $state<string | null>(null);
  /** Einträge, deren Zurücknehmen gerade läuft. */
  let laeuft = $state<Record<number, true>>({});

  async function laden() {
    ladeFehler = null;
    try {
      liste = await api.ignoriert();
    } catch (e) {
      ladeFehler = aktionsFehler(e, 'Laden fehlgeschlagen');
    }
  }

  async function zuruecknehmen(e: IgnoriertInfo) {
    if (laeuft[e.id]) return;
    laeuft[e.id] = true;
    try {
      await api.ignoriertZuruecknehmen(e.id);
      liste = liste?.filter((x) => x.id !== e.id) ?? null;
      meldung('Zurückgenommen – das Buch erscheint nach dem Scan wieder');
    } catch (err) {
      meldung(aktionsFehler(err, 'Zurücknehmen fehlgeschlagen'));
      void laden();
    } finally {
      delete laeuft[e.id];
    }
  }

  const angaben = (e: IgnoriertInfo) =>
    [GRUND[e.grund] ?? e.grund, ART[e.art] ?? e.art, `seit ${datum(e.seit)}`].join(' · ');

  void laden();
</script>

<section>
  <h2>Ignoriert</h2>
  <p class="hinweis">Entfernte Einträge, die der Scan übergeht, solange die Datei dieselbe bleibt.</p>
  {#if liste == null}
    <Laden fehler={ladeFehler} nochmals={() => void laden()} />
  {:else if liste.length === 0}
    <p class="leer">Keine ignorierten Einträge</p>
  {:else}
    <ul class="liste">
      {#each liste as e (e.id)}
        <li class="zeile">
          <div class="text">
            <span class="titel">{e.titel ?? e.pfad}</span>
            {#if e.titel != null}<span class="pfad">{e.pfad}</span>{/if}
            <span class="pfad">{angaben(e)}</span>
          </div>
          <button
            type="button"
            class="knopf text"
            disabled={laeuft[e.id] === true}
            onclick={() => void zuruecknehmen(e)}>Zurücknehmen</button
          >
        </li>
      {/each}
    </ul>
  {/if}
</section>

<style>
  h2 {
    margin: 0 0 0.75rem;
    font-size: 1.125rem;
    font-weight: 500;
  }
  .hinweis,
  .leer {
    margin: 0 0 0.75rem;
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
  .zeile {
    display: flex;
    align-items: center;
    gap: 0.75rem;
  }
  .text {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-width: 0;
  }
  .titel {
    font-weight: 500;
    overflow-wrap: anywhere;
  }
  .pfad {
    color: var(--outline);
    font-size: 0.75rem;
    overflow-wrap: anywhere;
  }
</style>
