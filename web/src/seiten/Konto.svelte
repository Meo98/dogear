<script lang="ts">
  // Eigenes Konto (nur unter eigenen Konten, Fähigkeit `konto`): Passwort ändern, angemeldete Geräte abmelden,
  // überall abmelden. Ohne die Fähigkeit (ABS-Betrieb) «Nicht verfügbar», ohne einen einzigen Konto-Aufruf.
  import Dialog from '../lib/ui/Dialog.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import { api } from '../lib/api/api';
  import { FAEHIGKEIT, type Geraet } from '../lib/api/modelle';
  import { datum } from '../lib/format';
  import { abmelden, ueberallAbmelden } from '../lib/sitzung.svelte';
  import { kann, rechteLaden } from '../verwaltung/rechte.svelte';

  const RECHTE_FEHLER = 'Konto konnte nicht geladen werden';

  /** Fähigkeiten beim Öffnen frisch geholt; vorher weder Inhalt noch «Nicht verfügbar». */
  let bereit = $state(false);
  let rechteFehler = $state(false);

  let alt = $state('');
  let neu = $state('');
  let wiederholung = $state('');
  let passwortFehler = $state<string | null>(null);
  let aendert = $state(false);

  let geraete = $state<Geraet[] | null>(null);
  let geraeteFehler = $state<string | null>(null);
  /** IDs der Geräte, deren Abmelden gerade läuft. */
  let meldetAb = $state<Record<string, true>>({});

  let fragen = $state(false);
  let ueberallLaeuft = $state(false);

  const verfuegbar = $derived(kann(FAEHIGKEIT.KONTO));

  const zeiten = (g: Geraet) =>
    `Angemeldet seit ${datum(g.erstellt)}` + (g.zuletztGenutzt != null ? `, zuletzt genutzt ${datum(g.zuletztGenutzt)}` : '');

  async function geraeteLaden() {
    geraeteFehler = null;
    try {
      geraete = await api.geraete();
    } catch (e) {
      geraeteFehler = e instanceof Error && e.message ? e.message : 'Laden fehlgeschlagen';
    }
  }

  async function oeffnen() {
    bereit = false;
    rechteFehler = false;
    rechteFehler = !(await rechteLaden());
    bereit = true;
    if (!rechteFehler && kann(FAEHIGKEIT.KONTO)) await geraeteLaden();
  }

  async function passwortAendern(e: SubmitEvent) {
    e.preventDefault();
    if (aendert) return;
    passwortFehler = null;
    if (neu !== wiederholung) {
      passwortFehler = 'Die Wiederholung passt nicht zum neuen Passwort';
      return;
    }
    aendert = true;
    try {
      await api.passwortAendern(alt, neu);
      alt = '';
      neu = '';
      wiederholung = '';
      meldung('Passwort geändert');
    } catch (err) {
      // Die Meldung des Servers (altes Passwort falsch, zu kurz, zu lang) steht wörtlich da.
      passwortFehler = err instanceof Error && err.message ? err.message : 'Ändern fehlgeschlagen';
    } finally {
      aendert = false;
    }
  }

  async function geraetAbmelden(g: Geraet) {
    if (meldetAb[g.id]) return;
    // Dieses Gerät: wie «Abmelden» im Menü (Wiedergabe speichern, Sitzung beenden, zur Anmeldung).
    if (g.diesesGeraet) {
      await abmelden();
      return;
    }
    meldetAb[g.id] = true;
    try {
      await api.geraetAbmelden(g.id);
      geraete = geraete?.filter((x) => x.id !== g.id) ?? null;
      meldung('Gerät abgemeldet');
    } catch (err) {
      meldung(err instanceof Error && err.message ? err.message : 'Abmelden fehlgeschlagen');
      // 404: schon weg; die Liste ist veraltet.
      void geraeteLaden();
    } finally {
      delete meldetAb[g.id];
    }
  }

  async function ueberall() {
    if (ueberallLaeuft) return;
    ueberallLaeuft = true;
    try {
      await ueberallAbmelden();
    } catch (err) {
      fragen = false;
      meldung(err instanceof Error && err.message ? err.message : 'Abmelden fehlgeschlagen');
    } finally {
      ueberallLaeuft = false;
    }
  }

  void oeffnen();
</script>

<section class="konto">
  <h1>Konto</h1>

  {#if !bereit}
    <Laden />
  {:else if rechteFehler}
    <Laden fehler={RECHTE_FEHLER} nochmals={() => void oeffnen()} />
  {:else if !verfuegbar}
    <p class="hinweis">Nicht verfügbar</p>
    <p class="hinweis klein">Passwort und Geräte lassen sich nur mit eigenen Liber-Konten hier verwalten.</p>
  {:else}
    <section>
      <h2>Passwort ändern</h2>
      <form class="formular" onsubmit={passwortAendern}>
        <label>
          <span>Altes Passwort</span>
          <input type="password" bind:value={alt} autocomplete="current-password" required />
        </label>
        <label>
          <span>Neues Passwort</span>
          <input type="password" bind:value={neu} autocomplete="new-password" required />
        </label>
        <label>
          <span>Neues Passwort wiederholen</span>
          <input type="password" bind:value={wiederholung} autocomplete="new-password" required />
        </label>
        {#if passwortFehler}
          <p class="fehler" role="alert">{passwortFehler}</p>
        {/if}
        <button type="submit" class="knopf" disabled={aendert}>Passwort ändern</button>
      </form>
    </section>

    <section>
      <h2>Geräte</h2>
      {#if geraete == null}
        <Laden fehler={geraeteFehler} nochmals={() => void geraeteLaden()} />
      {:else}
        <ul class="liste">
          {#each geraete as g (g.id)}
            <li class="zeile">
              <div class="text">
                <span class="name">{g.name}</span>
                {#if g.diesesGeraet}<span class="marke">Dieses Gerät</span>{/if}
                <span class="klein">{zeiten(g)}</span>
              </div>
              <button
                type="button"
                class="knopf text"
                disabled={meldetAb[g.id] === true}
                onclick={() => void geraetAbmelden(g)}>Abmelden</button
              >
            </li>
          {/each}
        </ul>
      {/if}
    </section>

    <section>
      <h2>Überall abmelden</h2>
      <p class="hinweis klein">Meldet alle Geräte und Browser dieses Kontos ab, auch diesen.</p>
      <button type="button" class="knopf" onclick={() => (fragen = true)}>Überall abmelden</button>
    </section>
  {/if}
</section>

<Dialog offen={fragen} titel="Überall abmelden?" schliessen={() => (fragen = false)}>
  {#snippet kinder()}
    <p>Alle Geräte und Browser werden abgemeldet, auch dieser. Danach meldest du dich überall neu an.</p>
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => (fragen = false)}>Abbrechen</button>
    <button type="button" class="knopf text" disabled={ueberallLaeuft} onclick={() => void ueberall()}
      >Überall abmelden</button
    >
  {/snippet}
</Dialog>

<style>
  .konto {
    display: flex;
    flex-direction: column;
    gap: 1.5rem;
    max-width: 50rem;
    padding: 1rem;
  }
  h1 {
    margin: 0;
  }
  h2 {
    margin: 0 0 0.75rem;
    font-size: 1.125rem;
    font-weight: 500;
  }
  p {
    margin: 0 0 0.75rem;
  }
  .hinweis {
    color: var(--outline);
  }
  .klein {
    font-size: 0.875rem;
  }
  .formular {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
    max-width: 22rem;
  }
  .formular label {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    font-size: 0.875rem;
  }
  .formular input {
    padding: 0.5rem;
    border: 1px solid var(--outline);
    border-radius: 0.25rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
  }
  .formular .knopf {
    align-self: flex-start;
  }
  .fehler {
    margin: 0;
    color: var(--error);
    font-size: 0.875rem;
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
  .name {
    font-weight: 500;
    overflow-wrap: anywhere;
  }
  .marke {
    align-self: flex-start;
    padding: 0 0.5rem;
    border-radius: 0.5rem;
    background: var(--primary-container);
    color: var(--on-primary-container);
    font-size: 0.75rem;
  }
  .text .klein {
    color: var(--outline);
    font-size: 0.75rem;
  }
</style>
