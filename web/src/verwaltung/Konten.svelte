<script lang="ts">
  // Benutzerverwaltung (nur Admins unter eigenen Konten, Fähigkeit `konten`): Liste, anlegen, Rechte und aktiv
  // umschalten, Passwort setzen, löschen mit Rückfrage. Ein 409 (letzter Admin, Name vergeben) steht als Meldung da.
  // Die Schalter zeigen immer den Stand des Servers: sie springen erst um, wenn er die Änderung bestätigt.
  // Das eigene Konto («Du») lässt sich hier weder sperren noch löschen; die eigenen Admin-Rechte abgeben geht nur
  // nach Rückfrage. Den letzten aktiven Admin schützt zusätzlich der Server (409).
  import Dialog from '../lib/ui/Dialog.svelte';
  import Laden from '../lib/ui/Laden.svelte';
  import { meldung } from '../lib/ui/Meldung.svelte';
  import { api } from '../lib/api/api';
  import type { KontoAendern, KontoInfo } from '../lib/api/modelle';
  import { datum } from '../lib/format';
  import { sitzung } from '../lib/sitzung.svelte';
  import { aktionsFehler } from './rechte.svelte';

  type Recht = 'admin' | 'aendern' | 'loeschen' | 'hochladen';
  const RECHTE: { recht: Recht; name: string }[] = [
    { recht: 'admin', name: 'Admin' },
    { recht: 'aendern', name: 'Ändern' },
    { recht: 'loeschen', name: 'Löschen' },
    { recht: 'hochladen', name: 'Hochladen' },
  ];

  let konten = $state<KontoInfo[] | null>(null);
  let ladeFehler = $state<string | null>(null);
  /** Fehler der letzten Aktion (409, 422, …), wörtlich vom Server. */
  let fehler = $state<string | null>(null);
  /** Konten, deren Änderung gerade läuft. */
  let laeuft = $state<Record<string, true>>({});

  let neu = $state({ name: '', passwort: '', admin: false, aendern: false, loeschen: false, hochladen: false });
  let legtAn = $state(false);

  let loeschen = $state<KontoInfo | null>(null);
  let loeschtGerade = $state(false);

  /** Eigenes Konto, dessen Admin-Recht nach Rückfrage abgegeben werden soll. */
  let abgeben = $state<KontoInfo | null>(null);

  let passwortFuer = $state<KontoInfo | null>(null);
  let passwort = $state('');
  let passwortFehler = $state<string | null>(null);
  let setzt = $state(false);

  async function laden() {
    ladeFehler = null;
    try {
      konten = await api.konten();
    } catch (e) {
      ladeFehler = aktionsFehler(e, 'Laden fehlgeschlagen');
    }
  }

  const ersetzen = (info: KontoInfo) => {
    konten = konten?.map((k) => (k.id === info.id ? info : k)) ?? null;
  };

  /** Das Konto der angemeldeten Sitzung. */
  const istIch = (k: KontoInfo) => sitzung.benutzer != null && k.name === sitzung.benutzer;

  function umschalten(k: KontoInfo, feld: Recht | 'aktiv', e: Event & { currentTarget: HTMLInputElement }) {
    const wert = e.currentTarget.checked;
    // Zurück auf den Serverstand; die Antwort setzt den neuen Wert.
    e.currentTarget.checked = k[feld];
    if (laeuft[k.id]) return;
    if (feld === 'admin' && !wert && istIch(k)) {
      abgeben = k;
      return;
    }
    void senden(k, feld, wert);
  }

  async function abgebenBestaetigt() {
    const k = abgeben;
    abgeben = null;
    if (k) await senden(k, 'admin', false);
  }

  async function senden(k: KontoInfo, feld: Recht | 'aktiv', wert: boolean) {
    const aenderung: KontoAendern = {
      admin: k.admin,
      aendern: k.aendern,
      loeschen: k.loeschen,
      hochladen: k.hochladen,
      aktiv: k.aktiv,
      [feld]: wert,
    };
    fehler = null;
    laeuft[k.id] = true;
    try {
      ersetzen(await api.kontoAendern(k.id, aenderung));
    } catch (err) {
      fehler = aktionsFehler(err, 'Ändern fehlgeschlagen');
    } finally {
      delete laeuft[k.id];
    }
  }

  async function anlegen(e: SubmitEvent) {
    e.preventDefault();
    if (legtAn) return;
    fehler = null;
    legtAn = true;
    try {
      const info = await api.kontoAnlegen({ ...neu, name: neu.name.trim() });
      konten = [...(konten ?? []), info];
      neu = { name: '', passwort: '', admin: false, aendern: false, loeschen: false, hochladen: false };
      meldung(`Konto «${info.name}» angelegt`);
    } catch (err) {
      fehler = aktionsFehler(err, 'Anlegen fehlgeschlagen');
    } finally {
      legtAn = false;
    }
  }

  async function loeschenBestaetigt() {
    const k = loeschen;
    if (!k || loeschtGerade) return;
    loeschtGerade = true;
    fehler = null;
    try {
      await api.kontoLoeschen(k.id);
      konten = konten?.filter((x) => x.id !== k.id) ?? null;
      meldung(`Konto «${k.name}» gelöscht`);
    } catch (err) {
      fehler = aktionsFehler(err, 'Löschen fehlgeschlagen');
    } finally {
      loeschen = null;
      loeschtGerade = false;
    }
  }

  function passwortFragen(k: KontoInfo) {
    passwort = '';
    passwortFehler = null;
    passwortFuer = k;
  }

  async function passwortSetzen(e: SubmitEvent) {
    e.preventDefault();
    const k = passwortFuer;
    if (!k || setzt) return;
    setzt = true;
    passwortFehler = null;
    try {
      await api.kontoPasswortSetzen(k.id, passwort);
      passwortFuer = null;
      passwort = '';
      meldung('Passwort gesetzt');
    } catch (err) {
      passwortFehler = aktionsFehler(err, 'Setzen fehlgeschlagen');
    } finally {
      setzt = false;
    }
  }

  void laden();
</script>

<section class="konten">
  <h2>Konten</h2>
  {#if fehler}
    <p class="fehler" role="alert">{fehler}</p>
  {/if}

  {#if konten == null}
    <Laden fehler={ladeFehler} nochmals={() => void laden()} />
  {:else}
    <ul class="liste">
      {#each konten as k (k.id)}
        <li class="zeile">
          <div class="kopf">
            <span class="name">{k.name}</span>
            {#if istIch(k)}<span class="marke du">Du</span>{/if}
            {#if !k.aktiv}<span class="marke">Gesperrt</span>{/if}
            <span class="klein">
              Seit {datum(k.erstellt)}{k.zuletztGesehen != null ? `, zuletzt gesehen ${datum(k.zuletztGesehen)}` : ''}
            </span>
          </div>
          <fieldset class="schalter" disabled={laeuft[k.id] === true}>
            <legend class="unsichtbar">Rechte von {k.name}</legend>
            {#each RECHTE as r (r.recht)}
              <label class="haekchen">
                <input type="checkbox" checked={k[r.recht]} onchange={(e) => umschalten(k, r.recht, e)} />
                {r.name}
              </label>
            {/each}
            {#if !istIch(k)}
              <label class="haekchen">
                <input type="checkbox" checked={k.aktiv} onchange={(e) => umschalten(k, 'aktiv', e)} />
                Aktiv
              </label>
            {/if}
          </fieldset>
          <div class="aktion">
            <button type="button" class="knopf text" onclick={() => passwortFragen(k)}>Passwort setzen</button>
            {#if !istIch(k)}
              <button type="button" class="knopf text" onclick={() => (loeschen = k)}>Konto löschen</button>
            {/if}
          </div>
        </li>
      {/each}
    </ul>
  {/if}

  <form class="formular" aria-label="Konto anlegen" onsubmit={anlegen}>
    <h3>Konto anlegen</h3>
    <label class="feld">
      <span>Name</span>
      <input type="text" bind:value={neu.name} autocomplete="off" autocapitalize="none" maxlength="64" required />
    </label>
    <label class="feld">
      <span>Passwort</span>
      <input type="password" bind:value={neu.passwort} autocomplete="new-password" required />
    </label>
    <fieldset class="schalter">
      <legend class="unsichtbar">Rechte</legend>
      {#each RECHTE as r (r.recht)}
        <label class="haekchen">
          <input type="checkbox" bind:checked={neu[r.recht]} />
          {r.name}
        </label>
      {/each}
    </fieldset>
    <button type="submit" class="knopf" disabled={legtAn}>Anlegen</button>
  </form>
</section>

<Dialog offen={loeschen != null} titel="Konto löschen?" schliessen={() => (loeschen = null)}>
  {#snippet kinder()}
    <p class="titel">«{loeschen?.name}»</p>
    <p>Das Konto wird gelöscht, samt Lesestand, Anfragen und angemeldeten Geräten. Die Bücher bleiben.</p>
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => (loeschen = null)}>Abbrechen</button>
    <button type="button" class="knopf text" disabled={loeschtGerade} onclick={() => void loeschenBestaetigt()}
      >Löschen</button
    >
  {/snippet}
</Dialog>

<Dialog offen={abgeben != null} titel="Eigene Admin-Rechte abgeben?" schliessen={() => (abgeben = null)}>
  {#snippet kinder()}
    <p>Du verlierst sofort den Zugang zur Benutzerverwaltung und zum Scan. Zurückgeben kann es nur ein anderer Admin.</p>
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => (abgeben = null)}>Abbrechen</button>
    <button type="button" class="knopf text" onclick={() => void abgebenBestaetigt()}>Abgeben</button>
  {/snippet}
</Dialog>

<Dialog offen={passwortFuer != null} titel="Passwort setzen" schliessen={() => (passwortFuer = null)}>
  {#snippet kinder()}
    <form id="passwort-setzen" class="formular" onsubmit={passwortSetzen}>
      <p>Neues Passwort für «{passwortFuer?.name}». Das Konto wird dabei auf allen Geräten abgemeldet.</p>
      <label class="feld">
        <span>Neues Passwort</span>
        <input type="password" bind:value={passwort} autocomplete="new-password" required />
      </label>
      {#if passwortFehler}
        <p class="fehler" role="alert">{passwortFehler}</p>
      {/if}
    </form>
  {/snippet}
  {#snippet knoepfe()}
    <button type="button" class="knopf text" onclick={() => (passwortFuer = null)}>Abbrechen</button>
    <button type="submit" form="passwort-setzen" class="knopf text" disabled={setzt}>Setzen</button>
  {/snippet}
</Dialog>

<style>
  h2 {
    margin: 0 0 0.75rem;
    font-size: 1.125rem;
    font-weight: 500;
  }
  h3 {
    margin: 0;
    font-size: 1rem;
    font-weight: 500;
  }
  p {
    margin: 0 0 0.75rem;
  }
  .fehler {
    color: var(--error);
    font-size: 0.875rem;
  }
  .liste {
    display: flex;
    flex-direction: column;
    gap: 1rem;
    margin: 0 0 1.5rem;
    padding: 0;
    list-style: none;
  }
  .zeile {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    padding-bottom: 1rem;
    border-bottom: 1px solid var(--outline);
  }
  .kopf {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    gap: 0.5rem;
  }
  .name,
  .titel {
    font-weight: 500;
    overflow-wrap: anywhere;
  }
  .marke {
    padding: 0 0.5rem;
    border-radius: 0.5rem;
    background: var(--error);
    color: var(--on-error);
    font-size: 0.75rem;
  }
  .marke.du {
    background: var(--primary-container);
    color: var(--on-primary-container);
  }
  .klein {
    color: var(--outline);
    font-size: 0.75rem;
  }
  .schalter {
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
  .aktion {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }
  .formular {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
    max-width: 22rem;
  }
  .feld {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    font-size: 0.875rem;
  }
  .feld input {
    padding: 0.5rem;
    border: 1px solid var(--outline);
    border-radius: 0.25rem;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
  }
  .formular > .knopf {
    align-self: flex-start;
  }
  .unsichtbar {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }
</style>
