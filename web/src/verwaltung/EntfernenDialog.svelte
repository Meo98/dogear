<script lang="ts">
  // Rückfrage vor dem Entfernen eines Eintrags (nur der Eintrag, nie Dateien). Unter ABS entfernt ABS den Eintrag;
  // unter eigenen Konten (Fähigkeit `ignorierliste`) löscht Liber die Zeile samt Lesestand und setzt sie auf die
  // Ignorierliste (Entscheid 15).
  // `eintrag` ist bindbar: null schliesst den Dialog. `onEntfernt` heisst: die Liste ist veraltet, neu laden
  // (nach Erfolg, aber auch nach 409 «geändert» und 404 «schon weg»).
  import Dialog from '../lib/ui/Dialog.svelte';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import { api } from '../lib/api/api';
  import { ApiFehler } from '../lib/api/fehler';
  import { FAEHIGKEIT, type EntfernGrund, type VerwaltungsEintrag } from '../lib/api/modelle';
  import { aktionsFehler, kann } from './rechte.svelte';

  let {
    eintrag = $bindable(),
    grund,
    onEntfernt,
  }: { eintrag: VerwaltungsEintrag | null; grund: EntfernGrund; onEntfernt: () => void } = $props();

  /** Was verloren geht (Ruling V3a, im ABS-Quelltext belegt). */
  const TEXT =
    'Der Eintrag wird entfernt, die Dateien bleiben. Lesestand aller Konten, Sammlungen und Playlists zu diesem Eintrag gehen verloren.';
  /** Eigene Konten: `fortschritt` hängt mit ON DELETE CASCADE an `buch`, der Lesestand aller Konten geht mit. */
  const TEXT_EIGEN =
    'Der Eintrag verschwindet aus der Bibliothek, die Dateien bleiben. Der Lesestand aller Konten zu diesem Eintrag geht verloren.';
  const IGNORIERT_EIGEN =
    'Er kommt auf die Ignorierliste und erscheint beim Scan nicht wieder, solange die Datei dieselbe bleibt. Unter «Ignoriert» lässt er sich zurücknehmen.';

  const eigen = $derived(kann(FAEHIGKEIT.IGNORIERLISTE));

  let laeuft = $state(false);
  /** Zuletzt gezeigter Titel, damit der Text beim Schliessen nicht leer wird. */
  let titel = $state('');
  $effect(() => {
    if (eintrag) titel = eintrag.buch.titel;
  });

  async function entfernen() {
    const e = eintrag;
    if (!e || laeuft) return;
    laeuft = true;
    try {
      await api.eintragEntfernen(e.buch.id, grund);
      eintrag = null;
      meldung('Eintrag entfernt');
      onEntfernt();
    } catch (fehler) {
      eintrag = null;
      meldung(aktionsFehler(fehler, 'Entfernen fehlgeschlagen'));
      if (fehler instanceof ApiFehler && (fehler.status === 409 || fehler.status === 404)) onEntfernt();
    } finally {
      laeuft = false;
    }
  }
</script>

<Dialog offen={eintrag != null} titel="Eintrag entfernen?" schliessen={() => (eintrag = null)}>
  {#snippet kinder()}
    <p class="titel">«{titel}»</p>
    {#if eigen}
      <p>{TEXT_EIGEN}</p>
      <p>{IGNORIERT_EIGEN}</p>
    {:else}
      <!-- Text (V3a) in einer Zeile: ein Umbruch im Markup gäbe Leerraum mitten im Satz. -->
      <p>{TEXT}</p>
      <p>Liegen die Dateien noch im Bibliotheksordner, erscheint der Eintrag beim nächsten Scan wieder.</p>
    {/if}
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => (eintrag = null)}>Abbrechen</button>
    <button type="button" class="knopf text" disabled={laeuft} onclick={() => void entfernen()}>Eintrag entfernen</button>
  {/snippet}
</Dialog>

<style>
  p {
    margin: 0 0 0.75rem;
  }
  .titel {
    font-weight: 500;
  }
</style>
