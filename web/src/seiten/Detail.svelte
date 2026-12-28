<script lang="ts" module>
  import type { Art, Fund } from '../lib/api/modelle';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import { anforderer } from '../suche/anforderer.svelte';

  /** Vorgabe: das globale Angebote-Blatt (App.svelte) mit der anderen Version öffnen. */
  const angeboteOeffnen = (fund: Fund, art: Art) => void anforderer.blattOeffnen(fund, art);

  /** Formate, die einer der Leser öffnen kann (wie `lesbar` in DetailScreen.kt). */
  const LESBAR = new Set(['EPUB', 'PDF', 'CBR', 'CBZ']);
</script>

<script lang="ts">
  // Buch-Detail wie DetailScreen.kt/DetailViewModel.kt, ohne Downloads: Cover, Angaben, Lesen/Anhören,
  // «Von vorn beginnen», Beschreibung und das Menü. Das Menü zeigt nach den Verwaltungsrechten «Bearbeiten»,
  // «Metadaten abgleichen», «Cover ändern», «In Audiobookshelf öffnen» und «Aus Bibliothek löschen»;
  // «Falsches Buch» hängt wie bisher nur an der eigenen Anfrage (ABS prüft das Löschrecht selbst).
  import Cover from '../lib/ui/Cover.svelte';
  import Dialog from '../lib/ui/Dialog.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import Symbol from '../lib/ui/Symbol.svelte';
  import Verweis from '../lib/Verweis.svelte';
  import { api } from '../lib/api/api';
  import { ApiFehler } from '../lib/api/fehler';
  import BearbeitenBlatt from '../verwaltung/BearbeitenBlatt.svelte';
  import { COVER_FALSCHER_TYP, COVER_ZU_GROSS, coverPruefen } from '../verwaltung/coverPruefen';
  import { absLink, aktionsFehler, rechteLaden, verwaltung } from '../verwaltung/rechte.svelte';
  import type { BuchDetail, FalscheVersion } from '../lib/api/modelle';
  import { dauer, restText } from '../lib/format';
  import { gehe } from '../lib/router';
  import { ohneHtml } from '../lib/text';
  import { vonVornSetzen } from '../lesen/fortschritt';
  import { wiedergabeVerwerfen } from '../hoeren/spieler.svelte';

  let {
    id,
    oeffneAngebote = angeboteOeffnen,
  }: { id: string; oeffneAngebote?: (fund: Fund, art: Art) => void } = $props();

  type Zustand = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; buch: BuchDetail };
  /** Offene Rückfrage vor dem Löschen (LoeschFrage in der App). */
  type Frage = 'loeschen' | 'falsch';

  let zustand = $state<Zustand>({ art: 'laedt' });
  let frage = $state<Frage | null>(null);
  /** Text des Dialogs: die zuletzt gestellte Frage, auch während er schliesst (frage ist dann schon null). */
  let gezeigt = $state<Frage>('loeschen');
  /** Löschen läuft am Server; Menü und Dialog sind solange gesperrt. */
  let loescht = $state(false);
  let menueOffen = $state(false);
  let beschreibungOffen = $state(false);
  let bearbeitenOffen = $state(false);
  /** Platzhalter, bis das Abgleich-Blatt (Task 11) da ist. */
  let abgleichOffen = $state(false);
  /** Cache-Buster nach einem neuen Cover (`?v=<Date.now()>`); null = die normale Adresse. */
  let coverVersion = $state<number | null>(null);
  let laedtHoch = $state(false);
  let dateiWahl: HTMLInputElement | undefined = $state();
  let auftrag = 0;

  // Sichtbarkeit nach den Global Constraints von Teil 7; der Server prüft jede Aktion trotzdem.
  const rechte = $derived(verwaltung.rechte);
  const darfAendern = $derived(rechte.aendern);
  const darfCover = $derived(rechte.aendern && rechte.hochladen && !rechte.coverImBuchordner);
  const darfLoeschen = $derived(rechte.loeschen);
  const absZiel = $derived(absLink(id));
  const coverSrc = $derived(api.coverUrl(id) + (coverVersion != null ? `?v=${coverVersion}` : ''));

  const buch = $derived(zustand.art === 'fertig' ? zustand.buch : null);
  const hoerbuch = $derived(buch?.kurz.format === 'HOERBUCH');
  const lesbar = $derived(buch != null && LESBAR.has(buch.kurz.format));
  const anteil = $derived(buch?.kurz.fortschritt ?? 0);
  const gelesen = $derived(anteil > 0);
  /** «240 Seiten · 37 % gelesen»; wie in der App mindestens 1 %, sobald angefangen. */
  const umfang = $derived(
    buch == null
      ? ''
      : [
          buch.seiten != null ? `${buch.seiten} Seiten` : null,
          buch.dauerSekunden != null ? dauer(buch.dauerSekunden) : null,
          gelesen ? `${Math.min(100, Math.max(1, Math.floor(anteil * 100)))} % gelesen` : null,
        ]
          .filter((t) => t != null)
          .join(' · '),
  );
  const beschreibung = $derived(buch?.beschreibung ? ohneHtml(buch.beschreibung) : '');

  const fehlerText = (e: unknown, sonst: string) => (e instanceof Error && e.message ? e.message : sonst);

  /** `still`: alte Anzeige bleibt, ein Fehler ersetzt sie nicht (Rückkehr vom Leser, nach «Von vorn»). */
  async function laden(still = false) {
    const nr = ++auftrag;
    if (!still) zustand = { art: 'laedt' };
    try {
      const d = await api.buch(id);
      if (nr === auftrag) zustand = { art: 'fertig', buch: d };
    } catch (e) {
      if (nr === auftrag && !still) zustand = { art: 'fehler', text: fehlerText(e, 'Laden fehlgeschlagen') };
    }
  }

  // Neues Buch (andere ID): neu laden und die Beschreibung wieder zuklappen.
  $effect(() => {
    void id;
    beschreibungOffen = false;
    bearbeitenOffen = false;
    coverVersion = null;
    void laden();
  });

  // Zurück aus dem Leser in einem anderen Tab: Fortschritt und «Weiterlesen» aktualisieren.
  $effect(() => {
    const wechsel = () => {
      if (document.visibilityState !== 'hidden' && zustand.art === 'fertig') void laden(true);
    };
    document.addEventListener('visibilitychange', wechsel);
    return () => document.removeEventListener('visibilitychange', wechsel);
  });

  /** «Von vorn beginnen»: setzt den Stand ausdrücklich auf den Anfang (einziger Weg zu isFinished:false). */
  async function vonVorn(d: BuchDetail) {
    const hoerbuch = d.kurz.format === 'HOERBUCH';
    const dauerSek = hoerbuch ? (d.dauerSekunden ?? d.kurz.dauerSekunden) : null;
    // Alle Felder ausdrücklich, wie der Server-Vertrag sie kennt (fertig/dauer null = nichts dazu sagen).
    const stand = { fertig: null, dauer: null, ...vonVornSetzen(hoerbuch, dauerSek ?? undefined) };
    // C11: eine laufende Wiedergabe (auch in anderen Tabs) schriebe sonst die alte Stelle zurück.
    if (hoerbuch) await wiedergabeVerwerfen(d.kurz.id);
    try {
      await api.fortschrittSetzen(d.kurz.id, stand);
    } catch (e) {
      // Das Web hat keinen lokalen Nachhol-Speicher: der Fehler geht direkt an den Benutzer.
      meldung(`Zurücksetzen fehlgeschlagen: ${fehlerText(e, 'Serverfehler')}`);
    }
    void laden(true);
  }

  function fragen(f: Frage) {
    menueOffen = false;
    if (loescht || !buch) return;
    if (f === 'falsch' && !buch.ausAnfrage) return;
    if (f === 'loeschen' && !darfLoeschen) return;
    gezeigt = f;
    frage = f;
  }

  /** Fund für das Angebote-Blatt: Titel/Autoren der Anfrage; ältere Server liefern sie nicht, dann die des Buchs. */
  function fundAus(falsch: FalscheVersion, d: BuchDetail): Fund {
    const ausAnfrage = falsch.titel.trim() !== '';
    return {
      quelleId: falsch.quelleId,
      titel: ausAnfrage ? falsch.titel : d.kurz.titel,
      autoren: ausAnfrage ? falsch.autoren : d.kurz.autor ? [d.kurz.autor] : [],
      coverUrl: null,
      jahr: null,
      beschreibung: null,
      reihe: null,
      reihenNummer: null,
    };
  }

  /** Bestätigte Rückfrage: der Server löscht; danach zurück zur Bibliothek (bei «Falsch» mit Angeboten). */
  async function bestaetigen() {
    const f = frage;
    const d = buch;
    if (!f || !d) return;
    frage = null;
    loescht = true;
    let falsch: FalscheVersion | null = null;
    try {
      if (f === 'loeschen') {
        await api.buchLoeschen(d.kurz.id);
      } else {
        falsch = await api.falschesBuch(d.kurz.id);
      }
      // C11: ein gelöschtes Buch spielt nirgends weiter.
      void wiedergabeVerwerfen(d.kurz.id);
      gehe({ seite: 'bibliothek' }, undefined, true);
    } catch (e) {
      // z. B. 403: der Server sagt, warum (fehlendes Löschrecht in ABS).
      meldung(fehlerText(e, 'Löschen fehlgeschlagen'));
      return;
    } finally {
      loescht = false;
    }
    if (!falsch) return;
    // Ausserhalb des Lösch-try: das Buch ist schon weg, ein Fehler hier ist kein Löschfehler.
    try {
      oeffneAngebote(fundAus(falsch, d), falsch.art);
    } catch (e) {
      meldung(fehlerText(e, 'Angebote konnten nicht geöffnet werden'));
    }
  }

  /** Text für einen gescheiterten Cover-Upload; ohne Servermeldung (z. B. ein Proxy davor) der feste Text. */
  function coverFehler(e: unknown): string {
    const status = e instanceof ApiFehler ? e.status : undefined;
    // 409: ABS legt Cover im Buchordner ab; die frischen Rechte blenden «Cover ändern» aus.
    if (status === 409) void rechteLaden();
    const ohneMeldung = e instanceof Error && /^Fehler \d+$/.test(e.message);
    if (ohneMeldung && status === 413) return COVER_ZU_GROSS;
    if (ohneMeldung && status === 415) return COVER_FALSCHER_TYP;
    return aktionsFehler(e, 'Cover konnte nicht hochgeladen werden');
  }

  function coverWaehlen() {
    menueOffen = false;
    if (!darfCover || laedtHoch) return;
    dateiWahl?.click();
  }

  /** Datei gewählt: vorprüfen, roh hochladen (Blob; der Browser setzt Content-Length) und das Bild neu laden. */
  async function coverGewaehlt(e: Event & { currentTarget: HTMLInputElement }) {
    const eingabe = e.currentTarget;
    const datei = eingabe.files?.[0];
    // Dieselbe Datei nochmals wählen soll wieder ein change auslösen.
    eingabe.value = '';
    if (!datei || laedtHoch) return;
    const problem = coverPruefen(datei);
    if (problem) {
      meldung(problem);
      return;
    }
    const buchId = id;
    laedtHoch = true;
    try {
      await api.coverHochladen(buchId, datei);
      if (buchId !== id) return;
      coverVersion = Date.now();
      meldung('Cover geändert');
    } catch (err) {
      meldung(coverFehler(err));
    } finally {
      laedtHoch = false;
    }
  }

  // Menü: Klick ausserhalb und Esc schliessen.
  let menueWurzel: HTMLElement | undefined = $state();
  function aussen(e: MouseEvent) {
    if (menueOffen && menueWurzel && !menueWurzel.contains(e.target as Node)) menueOffen = false;
  }
  function taste(e: KeyboardEvent) {
    if (e.key === 'Escape') menueOffen = false;
  }
</script>

<svelte:window onclick={aussen} onkeydown={taste} />

{#if zustand.art === 'laedt'}
  <Laden />
{:else if zustand.art === 'fehler'}
  <Laden fehler={zustand.text} nochmals={() => void laden()} />
{:else if buch}
  {@render inhalt(buch)}
{/if}

{#snippet inhalt(d: BuchDetail)}
  <article class="detail">
    <div class="oben">
      {#if darfAendern || darfCover || absZiel || darfLoeschen || d.ausAnfrage}
        <div class="menue-wurzel" bind:this={menueWurzel}>
          <button
            type="button"
            class="symbol-knopf"
            aria-label="Weitere Optionen"
            aria-haspopup="menu"
            aria-expanded={menueOffen}
            disabled={loescht}
            onclick={() => (menueOffen = !menueOffen)}><Symbol name="more_vert" /></button
          >
          {#if menueOffen}
            <div class="menue" role="menu">
              {#if darfAendern}
                <button
                  type="button"
                  role="menuitem"
                  class="eintrag"
                  onclick={() => {
                    menueOffen = false;
                    bearbeitenOffen = true;
                  }}>Bearbeiten</button
                >
                <button
                  type="button"
                  role="menuitem"
                  class="eintrag"
                  onclick={() => {
                    menueOffen = false;
                    abgleichOffen = true;
                  }}>Metadaten abgleichen</button
                >
              {/if}
              {#if darfCover}
                <button type="button" role="menuitem" class="eintrag" disabled={laedtHoch} onclick={coverWaehlen}
                  >Cover ändern</button
                >
              {/if}
              {#if absZiel}
                <a
                  role="menuitem"
                  class="eintrag"
                  href={absZiel}
                  target="_blank"
                  rel="noopener noreferrer"
                  onclick={() => (menueOffen = false)}>In Audiobookshelf öffnen</a
                >
              {/if}
              {#if darfLoeschen}
                <button type="button" role="menuitem" class="eintrag" onclick={() => fragen('loeschen')}
                  >Aus Bibliothek löschen</button
                >
              {/if}
              {#if d.ausAnfrage}
                <button type="button" role="menuitem" class="eintrag" onclick={() => fragen('falsch')}
                  >Falsches Buch … andere Version wählen</button
                >
              {/if}
            </div>
          {/if}
        </div>
      {/if}
      {#if darfCover}
        <input
          bind:this={dateiWahl}
          class="versteckt"
          type="file"
          accept="image/jpeg,image/png,image/webp"
          tabindex="-1"
          aria-hidden="true"
          onchange={coverGewaehlt}
        />
      {/if}
    </div>

    <div class="cover"><Cover src={coverSrc} titel={d.kurz.titel} /></div>

    <div class="angaben">
      <h1>{d.kurz.titel}</h1>
      {#if d.kurz.autor}<p class="autor">{d.kurz.autor}</p>{/if}
      {#if d.kurz.reihe}<p class="reihe">{d.kurz.reihe}</p>{/if}
      {#if umfang}<p>{umfang}</p>{/if}

      {#if hoerbuch}
        {#if gelesen && d.dauerSekunden != null}<p>{restText(d.dauerSekunden, anteil)}</p>{/if}
        <Verweis ziel={{ seite: 'hoeren', id: d.kurz.id }} class="knopf breit">
          {#snippet kinder()}{gelesen ? 'Weiterhören' : 'Anhören'}{/snippet}
        </Verweis>
      {:else if lesbar}
        <Verweis ziel={{ seite: 'lesen', id: d.kurz.id }} class="knopf breit">
          {#snippet kinder()}{gelesen ? 'Weiterlesen' : 'Lesen'}{/snippet}
        </Verweis>
      {:else}
        <p>Format wird noch nicht unterstützt</p>
      {/if}

      {#if gelesen && (hoerbuch || lesbar)}
        <button type="button" class="knopf text" onclick={() => void vonVorn(d)}>Von vorn beginnen</button>
      {/if}

      {#if beschreibung}
        <p class={['beschreibung', { offen: beschreibungOffen }]}>{beschreibung}</p>
        <button
          type="button"
          class="knopf text"
          aria-expanded={beschreibungOffen}
          onclick={() => (beschreibungOffen = !beschreibungOffen)}>{beschreibungOffen ? 'Weniger' : 'Mehr'}</button
        >
      {/if}
    </div>
  </article>

  <Dialog
    offen={frage != null}
    titel={gezeigt === 'falsch' ? 'Falsches Buch?' : 'Buch und Dateien endgültig löschen?'}
    schliessen={() => (frage = null)}
  >
    {#snippet kinder()}
      <p class="frage">
        {#if gezeigt === 'falsch'}
          «{d.kurz.titel}» und seine Dateien werden endgültig aus der Bibliothek gelöscht. Diese Version wird dir nicht mehr
          angeboten; danach wählst du eine andere.
        {:else}
          «{d.kurz.titel}» verschwindet samt Dateien für alle aus der Bibliothek. Das lässt sich nicht rückgängig machen.
        {/if}
      </p>
    {/snippet}
    {#snippet knoepfe()}
      <button type="button" class="knopf text" onclick={() => (frage = null)}>Abbrechen</button>
      <button type="button" class="knopf text" onclick={() => void bestaetigen()}
        >{gezeigt === 'falsch' ? 'Löschen und andere wählen' : 'Endgültig löschen'}</button
      >
    {/snippet}
  </Dialog>

  {#if darfAendern}
    <BearbeitenBlatt
      buchId={d.kurz.id}
      offen={bearbeitenOffen}
      schliessen={() => (bearbeitenOffen = false)}
      gespeichert={() => void laden(true)}
    />
  {/if}

  <Dialog offen={abgleichOffen} titel="Metadaten abgleichen" schliessen={() => (abgleichOffen = false)}>
    {#snippet kinder()}
      <p>Der Abgleich folgt in Kürze.</p>
    {/snippet}
    {#snippet knoepfe()}
      <button type="button" class="knopf text" onclick={() => (abgleichOffen = false)}>Schliessen</button>
    {/snippet}
  </Dialog>
{/snippet}

<style>
  .detail {
    display: grid;
    grid-template-columns: 1fr;
    grid-template-areas: 'oben' 'cover' 'angaben';
    gap: 1rem;
    max-width: 60rem;
    margin: 0 auto;
  }
  .oben {
    grid-area: oben;
    display: flex;
    justify-content: flex-end;
  }
  .cover {
    grid-area: cover;
    justify-self: center;
    width: 200px;
  }
  .angaben {
    grid-area: angaben;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 0.75rem;
    min-width: 0;
    text-align: center;
  }
  /* Ab 840 px: grosses Cover links, Angaben rechts. */
  @media (min-width: 840px) {
    .detail {
      grid-template-columns: 300px 1fr;
      grid-template-areas: 'cover oben' 'cover angaben';
      grid-template-rows: auto 1fr;
      column-gap: 2rem;
    }
    .cover {
      justify-self: stretch;
      width: 300px;
    }
    .angaben {
      align-items: flex-start;
      text-align: start;
    }
  }
  h1 {
    margin: 0;
    font-size: 1.5rem;
    font-weight: 400;
  }
  p {
    margin: 0;
    font-size: 0.875rem;
  }
  .autor {
    font-size: 1rem;
    font-weight: 500;
  }
  .reihe {
    color: var(--secondary);
  }
  .angaben :global(.knopf.breit) {
    width: 100%;
    max-width: 24rem;
    text-decoration: none;
  }
  .beschreibung {
    white-space: pre-line;
    text-align: start;
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 6;
    line-clamp: 6;
    overflow: hidden;
  }
  .beschreibung.offen {
    display: block;
    -webkit-line-clamp: unset;
    line-clamp: none;
  }
  .frage {
    font-size: 1rem;
  }
  .menue-wurzel {
    position: relative;
  }
  .symbol-knopf {
    display: flex;
    align-items: center;
    justify-content: center;
    width: 2.5rem;
    height: 2.5rem;
    border: none;
    border-radius: 50%;
    background: transparent;
    color: var(--on-surface);
    cursor: pointer;
  }
  .symbol-knopf:disabled {
    opacity: 0.4;
    cursor: default;
  }
  .symbol-knopf:focus-visible,
  .eintrag:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
  .menue {
    position: absolute;
    right: 0;
    top: calc(100% + 0.25rem);
    z-index: 2;
    display: flex;
    flex-direction: column;
    min-width: 16rem;
    padding: 0.5rem 0;
    border-radius: 0.25rem;
    background: var(--surface-container);
    box-shadow: 0 2px 6px rgb(0 0 0 / 0.3);
  }
  .versteckt {
    display: none;
  }
  .eintrag:disabled {
    opacity: 0.4;
    cursor: default;
  }
  a.eintrag {
    text-decoration: none;
  }
  .eintrag {
    padding: 0.75rem 1rem;
    border: none;
    background: none;
    color: var(--on-surface);
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
</style>
