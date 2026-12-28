<script lang="ts">
  // Startseite wie StartScreen.kt: «Weiterlesen & Weiterhören», dann die Vorschlagsreihen.
  // «Weiter» und Vorschläge laden parallel und getrennt; scheitern die Vorschläge, fehlen nur die Reihen.
  import Kachel from '../lib/ui/Kachel.svelte';
  import FundKachel from '../lib/ui/FundKachel.svelte';
  import Reihe from '../lib/ui/Reihe.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { api } from '../lib/api/api';
  import { ApiFehler } from '../lib/api/fehler';
  import type { BuchKurz, Vorschlaege } from '../lib/api/modelle';
  import { gehe } from '../lib/router';

  /** Hinweis des Servers, solange er die Vorschläge erst berechnet (kalter Cache), wie WIRD_BERECHNET. */
  const WIRD_BERECHNET = 'Vorschläge werden berechnet';
  /** Kalter Cache: alle 5 s nachfragen, höchstens fünfmal, solange die Seite sichtbar ist. */
  const MAX_NACHFRAGEN = 5;
  const NACHFRAGE_ABSTAND_MS = 5000;

  const wirdBerechnet = (v: Vorschlaege | null) => v != null && v.reihen.length === 0 && v.hinweis === WIRD_BERECHNET;
  // Hinweis des Servers, wenn die gewählten Genres gerade nichts Neues liefern (Server: KEINE_NEUEN):
  // dann «anpassen» statt erneut «wählen».
  const KEINE_NEUEN = 'Zu deinen Genres gibt es gerade keine neuen Vorschläge';
  const hinweisKnopf = (hinweis: string) => (hinweis === KEINE_NEUEN ? 'Genres anpassen' : 'Genres wählen');

  type Weiter = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; buecher: BuchKurz[] };

  let weiter = $state<Weiter>({ art: 'laedt' });
  /** null = lädt noch, gescheitert oder offline: keine Reihen, keine Meldung. */
  let vorschlaege = $state<Vorschlaege | null>(null);
  /** Nach allen Nachfragen immer noch «wird berechnet»: «Nochmals» statt Platzhalter. */
  let aufgegeben = $state(false);
  let sichtbar = $state(document.visibilityState !== 'hidden');

  const berechnet = $derived(wirdBerechnet(vorschlaege));
  const buecher = $derived(weiter.art === 'fertig' ? weiter.buecher : []);

  /** Holt die Vorschläge neu; ein Fehler lässt den bisherigen Stand stehen. */
  async function vorschlaegeNachladen() {
    try {
      const neu = await api.vorschlaege();
      vorschlaege = neu;
      if (!wirdBerechnet(neu)) aufgegeben = false;
    } catch {
      // Nur die Reihen fehlen; kein Fehlerzustand für den Start.
    }
  }

  /** «Weiter» holen; `still` lässt die alte Anzeige stehen, ein Fehler ersetzt sie dann nicht. */
  async function weiterLaden(still = false) {
    try {
      weiter = { art: 'fertig', buecher: await api.weiter() };
    } catch (e) {
      if (e instanceof ApiFehler && e.art === 'nichtErreichbar') vorschlaege = null;
      if (!still) weiter = { art: 'fehler', text: e instanceof Error ? e.message : 'Laden fehlgeschlagen' };
    }
  }

  function laden() {
    void vorschlaegeNachladen();
    void weiterLaden();
  }

  function nochmals() {
    weiter = { art: 'laedt' };
    laden();
  }

  /** Zurück in den Vordergrund (z. B. vom Leser in einem anderen Tab): still neu laden. */
  function aktualisieren() {
    if (weiter.art === 'laedt') return;
    void vorschlaegeNachladen();
    void weiterLaden(true);
  }

  function vorschlaegeNochmals() {
    aufgegeben = false;
    void vorschlaegeNachladen();
  }

  laden();

  $effect(() => {
    const wechsel = () => {
      const jetzt = document.visibilityState !== 'hidden';
      if (jetzt && !sichtbar) aktualisieren();
      sichtbar = jetzt;
    };
    document.addEventListener('visibilitychange', wechsel);
    return () => document.removeEventListener('visibilitychange', wechsel);
  });

  // Nachfragen bei kaltem Cache. Wird die Seite unsichtbar, bricht es ab und beginnt beim Zurückkommen neu.
  $effect(() => {
    if (!berechnet || aufgegeben || !sichtbar) return;
    let aus = false;
    let uhr: ReturnType<typeof setTimeout>;
    let n = 0;
    const schritt = async () => {
      await vorschlaegeNachladen();
      if (aus || !wirdBerechnet(vorschlaege)) return;
      if (++n >= MAX_NACHFRAGEN) aufgegeben = true;
      else uhr = setTimeout(schritt, NACHFRAGE_ABSTAND_MS);
    };
    uhr = setTimeout(schritt, NACHFRAGE_ABSTAND_MS);
    return () => {
      aus = true;
      clearTimeout(uhr);
    };
  });
</script>

{#if weiter.art === 'laedt'}
  <Laden />
{:else if weiter.art === 'fehler'}
  <Laden fehler={weiter.text} {nochmals} />
{:else}
  <div class="start">
    {#if buecher.length > 0}
      <Reihe titel="Weiterlesen & Weiterhören">
        {#snippet kinder()}
          {#each buecher as buch, i (i)}<Kachel {buch} />{/each}
        {/snippet}
      </Reihe>
    {:else}
      <section class="leer">
        <h2>Weiterlesen & Weiterhören</h2>
        <p>Noch nichts angefangen.</p>
      </section>
    {/if}

    {#if vorschlaege != null}
      {#if berechnet}
        <div class="berechnung">
          {#if aufgegeben}
            <span>Vorschläge sind noch nicht da.</span>
            <button type="button" class="knopf text" onclick={vorschlaegeNochmals}>Nochmals</button>
          {:else}
            <span class="kreis" aria-hidden="true"></span>
            <span role="status">Vorschläge werden berechnet …</span>
          {/if}
        </div>
      {:else}
        <!-- Index als Schlüssel: Reihentitel und IDs können sich doppeln. -->
        {#each vorschlaege.reihen as reihe, i (i)}
          {#if reihe.funde.length > 0}
            <Reihe titel={reihe.titel}>
              {#snippet kinder()}
                {#each reihe.funde as fund, j (j)}<FundKachel {fund} />{/each}
              {/snippet}
            </Reihe>
          {/if}
        {/each}
        {#if vorschlaege.hinweis}
          <div class="hinweis">
            <p>{vorschlaege.hinweis}</p>
            <button type="button" class="knopf" onclick={() => gehe({ seite: 'genres' })}>
              {hinweisKnopf(vorschlaege.hinweis)}
            </button>
          </div>
        {/if}
      {/if}
      <!-- Zeigt die Hinweiskarte schon «Genres anpassen», hier nicht nochmals. -->
      {#if vorschlaege?.hinweis !== KEINE_NEUEN}
        <button type="button" class="knopf text anpassen" onclick={() => gehe({ seite: 'genres' })}>
          Genres anpassen
        </button>
      {/if}
    {/if}
  </div>
{/if}

<style>
  .start {
    display: flex;
    flex-direction: column;
    gap: 1rem;
  }
  .leer h2 {
    margin: 0 0 0.5rem;
    font-size: 1rem;
    font-weight: 500;
  }
  .leer p {
    margin: 0;
    font-size: 0.875rem;
  }
  .berechnung {
    display: flex;
    align-items: center;
    gap: 0.75rem;
    font-size: 0.875rem;
  }
  .kreis {
    width: 1.25rem;
    height: 1.25rem;
    border: 2px solid var(--primary-container);
    border-top-color: var(--primary);
    border-radius: 50%;
    animation: drehen 1s linear infinite;
  }
  @keyframes drehen {
    to {
      transform: rotate(360deg);
    }
  }
  .hinweis {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 0.5rem;
    padding: 1rem;
    border: 1px solid var(--outline);
    border-radius: 0.75rem;
  }
  .hinweis p {
    margin: 0;
    font-size: 0.875rem;
  }
  .anpassen {
    align-self: center;
  }
</style>
