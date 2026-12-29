<script lang="ts">
  // Blatt «Metadaten abgleichen»: Suchfelder und Anbieter oben, darunter die Treffer mit Vorschau, Angaben
  // und Häkchen je Feld. Einmal in App.svelte eingehängt; der Zustand liegt im globalen `abgleich`.
  // Vorschaubilder nur über die Server-Route (nie eine Anbieter-URL), Beschreibungen nur als Text.
  import Blatt from '../lib/ui/Blatt.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { api } from '../lib/api/api';
  import { ANBIETER_NAME, FAEHIGKEIT, METADATEN_ANBIETER, type Treffer, type TrefferFeld } from '../lib/api/modelle';
  import { ohneHtml } from '../lib/text';
  import { abgleich } from './abgleich.svelte';
  import { kann, verwaltung } from './rechte.svelte';

  const FELDER: { feld: TrefferFeld; name: string }[] = [
    { feld: 'TITEL', name: 'Titel' },
    { feld: 'AUTOREN', name: 'Autor' },
    { feld: 'REIHE', name: 'Reihe' },
    { feld: 'BESCHREIBUNG', name: 'Beschreibung' },
    { feld: 'COVER', name: 'Cover' },
  ];

  const offen = $derived(abgleich.buch != null);
  const ergebnis = $derived(abgleich.ergebnis);
  /** Häkchen «Cover» nur mit Recht (Global Constraints). */
  const coverRecht = $derived(verwaltung.rechte.hochladen && !verwaltung.rechte.coverImBuchordner);

  /** Vom Benutzer geänderte Häkchen je Treffer; fehlt ein Eintrag, gilt die Vorgabe. */
  let wahl = $state<Record<string, TrefferFeld[]>>({});
  /** Treffer, deren Vorschau nicht geladen werden konnte. */
  let ohneBild = $state<Record<string, true>>({});

  // Neue Suche (neue Treffer-IDs) oder anderes Buch: Häkchen und Bildfehler vergessen.
  $effect(() => {
    void ergebnis;
    wahl = {};
    ohneBild = {};
  });

  /** Libers eigene Anbieter übernehmen kein iTunes-Cover (Lizenz); die Vorschau bleibt. Unter ABS übernimmt ABS es. */
  const nurVorschau = (t: Treffer) => t.anbieter === 'itunes' && kann(FAEHIGKEIT.EIGENE_ANBIETER);
  const erlaubt = (t: Treffer, f: TrefferFeld) => f !== 'COVER' || (coverRecht && t.hatCover && !nurVorschau(t));
  /** Vorgabe: alle Felder an, Cover nur mit Recht und Bild. */
  const vorgabe = (t: Treffer) => FELDER.map((f) => f.feld).filter((f) => erlaubt(t, f));
  const gewaehlt = (t: Treffer) => (wahl[t.trefferId] ?? vorgabe(t)).filter((f) => erlaubt(t, f));

  function umschalten(t: Treffer, f: TrefferFeld, an: boolean) {
    const rest = gewaehlt(t).filter((x) => x !== f);
    // Reihenfolge wie FELDER, damit der Server immer dieselbe Liste sieht.
    const neu = an ? [...rest, f] : rest;
    wahl[t.trefferId] = FELDER.map((x) => x.feld).filter((x) => neu.includes(x));
  }

  const beschreibung = (t: Treffer) => (t.beschreibung ? ohneHtml(t.beschreibung) : '');
  const reihe = (t: Treffer) => [t.reihe, t.reihenNummer].filter((x) => x).join(' ');
</script>

<Blatt {offen} titel="Metadaten abgleichen" schliessen={() => abgleich.schliessen()}>
  {#snippet kinder()}
    <form
      class="suche"
      role="search"
      onsubmit={(e) => {
        e.preventDefault();
        void abgleich.suchen();
      }}
    >
      <label>
        <span>Titel</span>
        <input type="text" bind:value={abgleich.titel} maxlength="300" />
      </label>
      <label>
        <span>Autor</span>
        <input type="text" bind:value={abgleich.autor} maxlength="300" />
      </label>
      <button type="submit" class="knopf" disabled={!abgleich.titel.trim()}>Suchen</button>
    </form>

    <div class="anbieter" role="group" aria-label="Anbieter">
      {#each METADATEN_ANBIETER as a (a)}
        <button
          type="button"
          class={['chip', { gewaehlt: abgleich.anbieter === a }]}
          aria-pressed={abgleich.anbieter === a}
          onclick={() => abgleich.anbieterWaehlen(a)}>{ANBIETER_NAME[a]}</button
        >
      {/each}
    </div>

    {#if abgleich.fehler}
      <p class="fehler" role="alert">{abgleich.fehler}</p>
    {/if}
    {#if abgleich.veraltet}
      <button type="button" class="knopf text" disabled={abgleich.laedtStand} onclick={() => void abgleich.neuLaden()}
        >Neu laden</button
      >
    {/if}

    {#if ergebnis?.art === 'laedt'}
      <Laden />
    {:else if ergebnis?.art === 'fehler'}
      <Laden fehler={ergebnis.text} nochmals={() => void abgleich.suchen()} />
    {:else if ergebnis?.art === 'fertig'}
      {#if ergebnis.treffer.length === 0}
        <p class="leer">
          {#if abgleich.anbieter === 'google'}
            Keine Treffer. Google Books begrenzt Anfragen ohne API-Schlüssel – anderen Anbieter versuchen.
          {:else}
            Keine Treffer
          {/if}
        </p>
      {:else}
        <ul class="liste">
          {#each ergebnis.treffer as t (t.trefferId)}
            <li class="treffer">
              <div class="kopf">
                <div class="bild">
                  {#if t.hatCover && !ohneBild[t.trefferId]}
                    <img
                      src={api.trefferCoverUrl(t.trefferId)}
                      alt=""
                      loading="lazy"
                      onerror={() => (ohneBild[t.trefferId] = true)}
                    />
                  {:else}
                    <span class="keinbild">Keine Vorschau</span>
                  {/if}
                </div>
                <div class="angaben">
                  <span class="titel">{t.titel}</span>
                  {#if t.untertitel}<span class="klein">{t.untertitel}</span>{/if}
                  {#if t.autoren}<span class="klein">{t.autoren}</span>{/if}
                  {#if t.jahr}<span class="klein">{t.jahr}</span>{/if}
                  {#if reihe(t)}<span class="klein">{reihe(t)}</span>{/if}
                </div>
              </div>
              {#if beschreibung(t)}<p class="beschreibung">{beschreibung(t)}</p>{/if}
              <fieldset class="felder">
                <legend class="unsichtbar">Übernehmen: {t.titel}</legend>
                {#each FELDER as f (f.feld)}
                  {#if f.feld === 'COVER' && coverRecht && nurVorschau(t)}
                    <span class="hinweis">iTunes-Cover nur als Vorschau</span>
                  {:else if f.feld !== 'COVER' || coverRecht}
                    <label class="haekchen">
                      <input
                        type="checkbox"
                        checked={gewaehlt(t).includes(f.feld)}
                        disabled={!erlaubt(t, f.feld)}
                        onchange={(e) => umschalten(t, f.feld, e.currentTarget.checked)}
                      />
                      {f.name}
                    </label>
                  {/if}
                {/each}
              </fieldset>
              <div class="aktion">
                <button
                  type="button"
                  class="knopf"
                  disabled={gewaehlt(t).length === 0 || abgleich.uebernimmt || abgleich.laedtStand}
                  onclick={() => void abgleich.uebernehmen(t.trefferId, gewaehlt(t))}>Übernehmen</button
                >
              </div>
            </li>
          {/each}
        </ul>
      {/if}
    {/if}
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => abgleich.schliessen()}>Schliessen</button>
  {/snippet}
</Blatt>

<style>
  .suche {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
  }
  .suche label {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    font-size: 0.875rem;
  }
  .suche input {
    padding: 0.5rem;
    border: 1px solid var(--outline);
    border-radius: 0.25rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
  }
  .suche .knopf {
    align-self: flex-end;
  }
  .anbieter {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
    margin: 0.75rem 0;
  }
  .chip {
    height: 2rem;
    padding: 0 1rem;
    border: 1px solid var(--outline);
    border-radius: 0.5rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
    font-size: 0.875rem;
    font-weight: 500;
    cursor: pointer;
  }
  .chip.gewaehlt {
    border-color: transparent;
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .chip:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .fehler {
    margin: 0 0 0.75rem;
    color: var(--error);
    font-size: 0.875rem;
  }
  .leer {
    margin: 0;
    text-align: center;
    color: var(--secondary);
    font-size: 0.875rem;
  }
  .liste {
    display: flex;
    flex-direction: column;
    gap: 1rem;
    margin: 0;
    padding: 0;
    list-style: none;
  }
  .treffer {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    padding-bottom: 1rem;
    border-bottom: 1px solid var(--outline);
  }
  .kopf {
    display: flex;
    gap: 0.75rem;
  }
  .bild {
    display: flex;
    flex: none;
    align-items: center;
    justify-content: center;
    width: 4rem;
    aspect-ratio: 2 / 3;
    border-radius: 0.25rem;
    background: var(--surface);
    overflow: hidden;
  }
  .bild img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .keinbild {
    padding: 0.25rem;
    color: var(--secondary);
    font-size: 0.625rem;
    text-align: center;
  }
  .angaben {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }
  .titel {
    font-weight: 500;
    overflow-wrap: anywhere;
  }
  .klein {
    color: var(--secondary);
    font-size: 0.75rem;
    overflow-wrap: anywhere;
  }
  /* Die ersten drei Zeilen der Beschreibung. */
  .beschreibung {
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 3;
    line-clamp: 3;
    margin: 0;
    overflow: hidden;
    font-size: 0.875rem;
    overflow-wrap: anywhere;
  }
  .felder {
    display: flex;
    flex-wrap: wrap;
    gap: 0.25rem 0.75rem;
    margin: 0;
    padding: 0;
    border: none;
  }
  .haekchen {
    display: flex;
    align-items: center;
    gap: 0.25rem;
    font-size: 0.875rem;
  }
  .hinweis {
    color: var(--secondary);
    font-size: 0.875rem;
  }
  .unsichtbar {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }
  .aktion {
    display: flex;
    justify-content: flex-end;
  }
</style>
