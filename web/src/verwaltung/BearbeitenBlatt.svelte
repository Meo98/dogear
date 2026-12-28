<script lang="ts" module>
  import type { MetadatenStand } from '../lib/api/modelle';

  /** Feldnamen aus «Ungültig: <feld>» (Server) → Beschriftung im Formular. */
  const FELDER = {
    titel: 'Titel',
    autoren: 'Autor',
    reihe: 'Reihe',
    reihenNummer: 'Nr.',
    beschreibung: 'Beschreibung',
  } as const;
  type Feld = keyof typeof FELDER;

  const istFeld = (f: string): f is Feld => Object.hasOwn(FELDER, f);

  /** Höchstlängen wie `metadatenPruefen` (Regeln.kt); der Server prüft trotzdem. */
  const MAX_AUTOREN = 10;
  const MAX_AUTOR = 200;
  const MAX = {
    titel: 300,
    // Ein Feld für alle Autoren: bis zu 10 × 200 Zeichen samt «, » dazwischen.
    autoren: MAX_AUTOREN * MAX_AUTOR + (MAX_AUTOREN - 1) * 2,
    reihe: 200,
    reihenNummer: 20,
    beschreibung: 20_000,
  } as const satisfies Record<Feld, number>;

  /** «Autor» im Formular: an Komma getrennt, getrimmt, Leere fallen weg (V5). */
  export function autorenAus(text: string): string[] {
    return text
      .split(',')
      .map((a) => a.trim())
      .filter((a) => a !== '');
  }

  const leerZuNull = (s: string) => (s.trim() === '' ? null : s.trim());

</script>

<script lang="ts">
  // Buch bearbeiten: Titel (roh, wie in ABS), Autoren, Reihe, Nr. und Beschreibung. Gespeichert wird mit
  // dem beim Laden gelesenen `stand`; hat sich das Buch inzwischen geändert (409), bleibt das Formular
  // gefüllt und «Neu laden» holt den aktuellen Stand.
  import Blatt from '../lib/ui/Blatt.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { api } from '../lib/api/api';
  import { ApiFehler } from '../lib/api/fehler';
  import { aktionsFehler } from './rechte.svelte';
  import { bereinigterTitel, siehtWieDateinameAus } from './dateiname';

  let {
    buchId,
    offen,
    schliessen,
    gespeichert,
  }: { buchId: string; offen: boolean; schliessen: () => void; gespeichert: () => void } = $props();

  const id = $props.id();

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; stand: number };
  let zustand = $state<Zustand>({ art: 'laedt' });
  let titel = $state('');
  let autor = $state('');
  let reihe = $state('');
  let nummer = $state('');
  let beschreibung = $state('');
  /** Speichern läuft. */
  let laeuft = $state(false);
  /** 409: inzwischen geändert; das Formular bleibt, «Neu laden» holt den neuen Stand. */
  let konflikt = $state<string | null>(null);
  /** 400: das vom Server genannte ungültige Feld. */
  let feldFehler = $state<Feld | null>(null);
  /** Sonstiger Fehler beim Speichern (z. B. 403, 503 Prüfmodus). */
  let fehler = $state<string | null>(null);
  let auftrag = 0;

  function fuellen(m: MetadatenStand) {
    titel = m.titel;
    autor = m.autoren.join(', ');
    reihe = m.reihe ?? '';
    nummer = m.reihenNummer ?? '';
    beschreibung = m.beschreibung ?? '';
    zustand = { art: 'fertig', stand: m.stand };
  }

  async function laden() {
    const nr = ++auftrag;
    zustand = { art: 'laedt' };
    konflikt = null;
    feldFehler = null;
    fehler = null;
    try {
      const m = await api.metadaten(buchId);
      if (nr === auftrag) fuellen(m);
    } catch (e) {
      if (nr === auftrag) zustand = { art: 'fehler', text: aktionsFehler(e, 'Laden fehlgeschlagen') };
    }
  }

  // Beim Öffnen (auch für ein anderes Buch) frisch laden; ein spätes Ergebnis nach dem Schliessen zählt nicht.
  $effect(() => {
    void buchId;
    if (offen) void laden();
    else auftrag++;
  });

  async function speichern(e: SubmitEvent) {
    e.preventDefault();
    if (zustand.art !== 'fertig' || laeuft) return;
    const nr = auftrag;
    laeuft = true;
    konflikt = null;
    feldFehler = null;
    fehler = null;
    try {
      await api.metadatenSetzen(buchId, {
        titel: titel.trim(),
        autoren: autorenAus(autor),
        reihe: leerZuNull(reihe),
        reihenNummer: leerZuNull(nummer),
        // Unverändert genau so zurück, damit der Server sie als gleich erkennt (ABS-HTML bleibt).
        beschreibung: beschreibung.trim() === '' ? null : beschreibung,
        stand: zustand.stand,
      });
      if (nr !== auftrag) return;
      schliessen();
      gespeichert();
    } catch (err) {
      if (nr !== auftrag) return;
      const status = err instanceof ApiFehler ? err.status : undefined;
      const feld = status === 400 ? /^Ungültig: (\w+)$/.exec(err instanceof Error ? err.message : '')?.[1] : undefined;
      if (status === 409) konflikt = aktionsFehler(err, 'Inzwischen geändert – bitte neu laden');
      else if (feld && istFeld(feld)) feldFehler = feld;
      else fehler = aktionsFehler(err, 'Speichern fehlgeschlagen');
    } finally {
      laeuft = false;
    }
  }

  /** Sieht der Titel wie ein Dateiname aus, den bereinigten anbieten (gespeichert wird erst mit «Speichern»). */
  const vorschlag = $derived.by(() => {
    if (!siehtWieDateinameAus(titel)) return null;
    const v = bereinigterTitel(titel);
    return v !== '' && v !== titel ? v : null;
  });

  const ungueltig = (f: Feld) => (feldFehler === f ? 'true' : undefined);
  /** aria-describedby: Hilfetext (falls vorhanden) und, bei Fehler, der Hinweis am Feld. */
  const beschrieben = (f: Feld, hilfe?: string) =>
    [hilfe, feldFehler === f ? `${id}-${f}-fehler` : undefined].filter((t) => t != null).join(' ') || undefined;
</script>

<Blatt {offen} titel="Bearbeiten" {schliessen}>
  {#snippet kinder()}
    {#if zustand.art === 'laedt'}
      <Laden />
    {:else if zustand.art === 'fehler'}
      <Laden fehler={zustand.text} nochmals={() => void laden()} />
    {:else}
      <form id="{id}-form" class="formular" onsubmit={speichern} novalidate>
        {#if konflikt}
          <div class="konflikt" role="alert">
            <p>{konflikt}</p>
            <button type="button" class="knopf text" onclick={() => void laden()}>Neu laden</button>
          </div>
        {/if}
        {@render feld('titel', titel, (w) => (titel = w))}
        {#if vorschlag}
          <button type="button" class="knopf text vorschlag" onclick={() => (titel = vorschlag)}
            >Vorschlag: {vorschlag} übernehmen</button
          >
        {/if}
        <div class="feld">
          <label for="{id}-autoren">Autor</label>
          <input
            id="{id}-autoren"
            bind:value={autor}
            maxlength={MAX.autoren}
            aria-invalid={ungueltig('autoren')}
            aria-describedby={beschrieben('autoren', `${id}-autoren-hilfe`)}
          />
          <small id="{id}-autoren-hilfe">Mehrere mit Komma trennen, höchstens {MAX_AUTOREN} Autoren</small>
          {@render hinweis('autoren')}
        </div>
        <div class="reihe">
          {@render feld('reihe', reihe, (w) => (reihe = w))}
          {@render feld('reihenNummer', nummer, (w) => (nummer = w))}
        </div>
        <div class="feld">
          <label for="{id}-beschreibung">Beschreibung</label>
          <textarea
            id="{id}-beschreibung"
            rows="8"
            bind:value={beschreibung}
            maxlength={MAX.beschreibung}
            aria-invalid={ungueltig('beschreibung')}
            aria-describedby={beschrieben('beschreibung')}
          ></textarea>
          {@render hinweis('beschreibung')}
        </div>
        {#if fehler}<p class="fehler" role="alert">{fehler}</p>{/if}
      </form>
    {/if}
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={schliessen}>Abbrechen</button>
    <button type="submit" form="{id}-form" class="knopf" disabled={zustand.art !== 'fertig' || laeuft}>Speichern</button>
  {/snippet}
</Blatt>

{#snippet feld(f: Feld, wert: string, setzen: (w: string) => void)}
  <div class="feld">
    <label for="{id}-{f}">{FELDER[f]}</label>
    <input
      id="{id}-{f}"
      value={wert}
      maxlength={MAX[f]}
      oninput={(e) => setzen(e.currentTarget.value)}
      aria-invalid={ungueltig(f)}
      aria-describedby={beschrieben(f)}
    />
    {@render hinweis(f)}
  </div>
{/snippet}

{#snippet hinweis(f: Feld)}
  {#if feldFehler === f}<small id="{id}-{f}-fehler" class="fehler">Ungültig: {FELDER[f]}</small>{/if}
{/snippet}

<style>
  .formular {
    display: flex;
    flex-direction: column;
    gap: 1rem;
  }
  .feld {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    flex: 1;
    min-width: 0;
  }
  .reihe {
    display: flex;
    gap: 0.75rem;
  }
  .reihe > :global(.feld:last-child) {
    flex: 0 0 6rem;
  }
  label {
    font-size: 0.875rem;
  }
  input,
  textarea {
    padding: 0.75rem 1rem;
    border: 1px solid var(--outline);
    border-radius: 0.25rem;
    background: var(--surface);
    color: var(--on-surface);
    font: inherit;
    font-size: 1rem;
  }
  textarea {
    resize: vertical;
  }
  input:focus-visible,
  textarea:focus-visible {
    outline: 2px solid var(--primary);
    border-color: transparent;
  }
  input[aria-invalid='true'],
  textarea[aria-invalid='true'] {
    border-color: var(--error);
  }
  small {
    font-size: 0.75rem;
    color: var(--secondary);
  }
  .fehler {
    margin: 0;
    color: var(--error);
  }
  .vorschlag {
    align-self: flex-start;
    margin-top: -0.5rem;
    height: auto;
    text-align: left;
  }
  .konflikt {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 0.5rem;
    padding: 0.5rem 0.75rem;
    border-radius: 0.5rem;
    border: 1px solid var(--error);
    color: var(--error);
  }
  .konflikt p {
    margin: 0;
  }
</style>
