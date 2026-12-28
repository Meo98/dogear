<script lang="ts" module>
  import type { Anfrage } from '../lib/api/modelle';

  /** Abstand des Neuladens in ms, solange die Seite sichtbar ist (wie AnfragenViewModel). */
  const INTERVALL_MS = 10_000;

  /** Text des Stand-Chips wie `standText` in der App: Wartet / Lädt 42 % / Fertig / In der Bibliothek / Fehlgeschlagen. */
  function standText(a: Anfrage): string {
    switch (a.stand) {
      case 'WARTET':
        return 'Wartet';
      case 'LAEDT':
        return a.fortschritt != null ? `Lädt ${Math.min(100, Math.max(0, Math.floor(a.fortschritt * 100)))} %` : 'Lädt';
      case 'FERTIG':
        return 'Fertig';
      case 'IN_BIBLIOTHEK':
        return 'In der Bibliothek';
      case 'FEHLGESCHLAGEN':
        return 'Fehlgeschlagen';
    }
  }

  /** Ladefortschritt 0..100 für den Balken. */
  const ladeProzent = (anteil: number) => Math.round(Math.min(1, Math.max(0, anteil)) * 100);

  /** «Andere Version» wie `andereVersionMoeglich`: nur fehlgeschlagen und mit Quelle. */
  const andereVersionMoeglich = (a: Anfrage) => a.stand === 'FEHLGESCHLAGEN' && a.quelleId.trim() !== '';
</script>

<script lang="ts">
  // Reiter «Meine Anfragen» wie AnfragenScreen.kt: lädt alle 10 s neu, aber nur, solange die Seite
  // offen und sichtbar ist. «Nochmals» und «Andere Version» (Angebote-Blatt aus der Suche).
  import Laden from '../lib/ui/Laden.svelte';
  import Verweis from '../lib/Verweis.svelte';
  import { api } from '../lib/api/api';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import { anforderer } from '../suche/anforderer.svelte';

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; anfragen: Anfrage[] };

  let zustand = $state<Zustand>({ art: 'laedt' });
  /** Anfragen, deren «Nochmals» gerade läuft (Doppelklick-Sperre). */
  let laufendeNochmals = new Set<number>();

  const fehlerText = (e: unknown, sonst: string) => (e instanceof Error && e.message ? e.message : sonst);

  /** Stilles Neuladen: eine angezeigte Liste bleibt bei einem Fehler stehen. */
  async function aktualisieren() {
    let neu: Zustand;
    try {
      neu = { art: 'fertig', anfragen: await api.anfragen() };
    } catch (e) {
      neu = { art: 'fehler', text: fehlerText(e, 'Laden fehlgeschlagen') };
    }
    if (neu.art === 'fertig' || zustand.art !== 'fertig') zustand = neu;
  }

  function nochmalsLaden() {
    zustand = { art: 'laedt' };
    void aktualisieren();
  }

  // Schleife: sofort laden, dann alle 10 s. Unsichtbar oder Seite verlassen beendet sie;
  // wieder sichtbar startet sie neu (wie LifecycleResumeEffect). `runde` erkennt eine alte Schleife.
  $effect(() => {
    let runde = 0;
    let uhr: ReturnType<typeof setTimeout> | undefined;

    const stoppen = () => {
      runde++;
      clearTimeout(uhr);
    };
    const starten = () => {
      stoppen();
      const meine = runde;
      const schritt = async () => {
        await aktualisieren();
        if (meine === runde) uhr = setTimeout(schritt, INTERVALL_MS);
      };
      void schritt();
    };
    const wechsel = () => (document.visibilityState === 'visible' ? starten() : stoppen());

    // Im Hintergrund geöffnet: einmal laden, die Schleife startet erst beim Sichtbarwerden.
    if (document.visibilityState === 'visible') starten();
    else void aktualisieren();
    document.addEventListener('visibilitychange', wechsel);
    return () => {
      document.removeEventListener('visibilitychange', wechsel);
      stoppen();
    };
  });

  async function nochmals(a: Anfrage) {
    if (!a.nochmalsMoeglich || laufendeNochmals.has(a.id)) return;
    laufendeNochmals.add(a.id);
    try {
      await api.nochmals(a.id);
      await aktualisieren();
    } catch (e) {
      meldung(fehlerText(e, 'Nochmals fehlgeschlagen'));
    } finally {
      laufendeNochmals.delete(a.id);
    }
  }

  /** Öffnet das Angebote-Blatt zur Quelle der Anfrage (Titel/Autoren aus der Anfrage). */
  function andereVersion(a: Anfrage) {
    if (!andereVersionMoeglich(a)) return;
    void anforderer.blattOeffnen(
      {
        quelleId: a.quelleId,
        titel: a.titel,
        autoren: [...a.autoren],
        coverUrl: null,
        jahr: null,
        beschreibung: null,
        reihe: null,
        reihenNummer: null,
      },
      a.art,
    );
  }
</script>

<div class="anfragen">
  {#if zustand.art === 'laedt'}
    <Laden />
  {:else if zustand.art === 'fehler'}
    <Laden fehler={zustand.text} nochmals={nochmalsLaden} />
  {:else if zustand.anfragen.length === 0}
    <p class="leer">Noch keine Anfragen. Such ein Buch und tippe auf «Buch anfordern».</p>
  {:else}
    <ul class="liste">
      {#each zustand.anfragen as a (a.id)}
        <li class="zeile">
          <div class="text">
            <span class="titel">{a.titel}</span>
            <span class="klein">
              {[a.autoren.length > 0 ? a.autoren.join(', ') : null, a.art === 'HOERBUCH' ? 'Hörbuch' : 'Buch']
                .filter((t) => t != null)
                .join(' · ')}
            </span>
            {#if a.meldung && a.stand === 'FEHLGESCHLAGEN'}
              <span class="klein fehler">{a.meldung}</span>
            {:else if a.meldung && a.stand === 'FERTIG'}
              <!-- «Fertig» mit Hinweis: Buch ist da, nur nicht automatisch zugeordnet. -->
              <span class="klein">{a.meldung}</span>
            {/if}
            {#if a.stand === 'LAEDT' && a.fortschritt != null}
              <div
                class="balken"
                role="progressbar"
                aria-label="Ladefortschritt"
                aria-valuemin="0"
                aria-valuemax="100"
                aria-valuenow={ladeProzent(a.fortschritt)}
              >
                <div style:width="{ladeProzent(a.fortschritt)}%"></div>
              </div>
            {/if}
            {#if a.nochmalsMoeglich || andereVersionMoeglich(a)}
              <div class="knoepfe">
                {#if a.nochmalsMoeglich}
                  <button type="button" class="textknopf" onclick={() => void nochmals(a)}>Nochmals</button>
                {/if}
                {#if andereVersionMoeglich(a)}
                  <button type="button" class="textknopf" onclick={() => andereVersion(a)}>Andere Version</button>
                {/if}
              </div>
            {/if}
          </div>
          {#if a.stand === 'IN_BIBLIOTHEK' && a.buchId}
            <Verweis ziel={{ seite: 'buch', id: a.buchId }} class="stand stand-link">
              {#snippet kinder()}{standText(a)}{/snippet}
            </Verweis>
          {:else}
            <span class={['stand', { fehler: a.stand === 'FEHLGESCHLAGEN' }]}>{standText(a)}</span>
          {/if}
        </li>
      {/each}
    </ul>
  {/if}
</div>

<style>
  .liste {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    margin: 0;
    padding: 0;
    list-style: none;
  }
  .zeile {
    display: flex;
    align-items: center;
    gap: 0.75rem;
    padding: 0.5rem 0;
  }
  .text {
    display: flex;
    flex: 1;
    flex-direction: column;
    gap: 0.125rem;
    min-width: 0;
  }
  .titel {
    display: -webkit-box;
    overflow: hidden;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    font-weight: 500;
  }
  .klein {
    color: var(--secondary);
    font-size: 0.8125rem;
  }
  .fehler {
    color: var(--error);
  }
  .balken {
    height: 4px;
    margin-top: 0.25rem;
    border-radius: 2px;
    overflow: hidden;
    background: var(--primary-container);
  }
  .balken > div {
    height: 100%;
    background: var(--primary);
  }
  .knoepfe {
    display: flex;
    flex-wrap: wrap;
    gap: 0.25rem;
  }
  /* TextButton wie in der App. */
  .textknopf {
    height: 2.25rem;
    padding: 0 0.75rem;
    margin-left: -0.75rem;
    border: none;
    border-radius: 1.125rem;
    background: transparent;
    color: var(--primary);
    font: inherit;
    font-size: 0.875rem;
    font-weight: 500;
    cursor: pointer;
  }
  .textknopf + .textknopf {
    margin-left: 0;
  }
  .textknopf:hover {
    background: color-mix(in srgb, var(--primary) 8%, transparent);
  }
  .textknopf:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  /* AssistChip wie in der App; in der Bibliothek ein Link zum Buch. */
  .anfragen :global(.stand) {
    flex-shrink: 0;
    padding: 0.375rem 0.75rem;
    border: 1px solid var(--outline);
    border-radius: 0.5rem;
    color: var(--on-surface);
    font-size: 0.875rem;
    font-weight: 500;
    white-space: nowrap;
  }
  .anfragen :global(.stand.fehler) {
    color: var(--error);
  }
  .anfragen :global(.stand-link) {
    text-decoration: none;
  }
  .anfragen :global(.stand-link:hover) {
    background: color-mix(in srgb, var(--on-surface) 8%, transparent);
  }
  .anfragen :global(.stand-link:focus-visible) {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .leer {
    margin: 2rem 0;
    text-align: center;
    color: var(--secondary);
  }
</style>
