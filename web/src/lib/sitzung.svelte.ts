// Web-Sitzung: wer angemeldet ist und ob das schon geprüft wurde. Jede 401 der API meldet ab
// und führt zur Anmeldung, mit dem Weg zurück zur aktuellen Seite.
import { api, onAbgelaufen } from './api/api';
import { gehe, route, zielAus } from './router';
import { Speicherer } from '../lesen/speicherer';
import { spieler } from '../hoeren/spieler.svelte';
import { rechteLaden, rechteZuruecksetzen } from '../verwaltung/rechte.svelte';

export const sitzung: { benutzer: string | null; geprueft: boolean } = $state({
  benutzer: null,
  geprueft: false,
});

function angemeldet(benutzer: string) {
  sitzung.benutzer = benutzer;
  Speicherer.konto = benutzer;
  void Speicherer.nachreichen();
  // Verwaltungsrechte des Kontos (für den Eintrag «Verwaltung» im Konto-Menü).
  void rechteLaden();
}

function abgemeldet() {
  sitzung.benutzer = null;
  rechteZuruecksetzen();
}

/**
 * Ersetzt den Eintrag (statt anzuhängen): nach der Anmeldung steht dort wieder die Seite, und ein
 * direkt geöffneter Leser führt mit «Zurück» zur Detailseite statt noch einmal zu sich selbst (C14).
 */
function zurAnmeldung() {
  if (route.ziel.seite === 'anmelden') return;
  gehe({ seite: 'anmelden' }, { zurueck: location.pathname + location.search }, true);
}

onAbgelaufen(() => {
  abgemeldet();
  zurAnmeldung();
});

/** Beim Start: besteht schon eine Sitzung? Sonst zur Anmeldung. */
export async function pruefen(): Promise<void> {
  try {
    angemeldet((await api.ich()).benutzer);
  } catch {
    // 401 hat schon zur Anmeldung geführt; sonst (Server weg) zeigt die Anmeldung den Fehler.
    abgemeldet();
    zurAnmeldung();
  } finally {
    sitzung.geprueft = true;
  }
}

/** Meldet an und geht zurück zu `zurueck` (aus history.state) oder zum Start. Wirft `ApiFehler`. */
export async function anmelden(benutzer: string, passwort: string): Promise<void> {
  const ich = await api.anmelden(benutzer, passwort);
  sitzung.geprueft = true;
  angemeldet(ich.benutzer);
  const zurueck = (route.zustand as { zurueck?: unknown } | null)?.zurueck;
  const ziel = typeof zurueck === 'string' ? zielAus(new URL(zurueck, location.origin)) : null;
  gehe(ziel && ziel.seite !== 'unbekannt' && ziel.seite !== 'anmelden' ? ziel : { seite: 'start' }, undefined, true);
}

/** Zuerst die Wiedergabe beenden: der Hörstand wird noch mit der Sitzung gespeichert. */
async function wiedergabeBeenden() {
  try {
    await spieler.beenden();
  } catch {
    // Speichern gescheitert: abgemeldet wird trotzdem.
  }
}

/** Sitzung beenden (der Server widerruft ihren Token und löscht das Cookie), dann zur Anmeldung. */
async function sitzungBeenden() {
  try {
    await api.abmelden();
  } catch {
    // abgelaufen oder nicht erreichbar: lokal trotzdem abmelden.
  }
  abgemeldet();
  Speicherer.konto = null;
  gehe({ seite: 'anmelden' }, undefined, true);
}

/** Meldet ab; auch wenn der Server nicht antwortet, ist die Sitzung hier zu Ende. */
export async function abmelden(): Promise<void> {
  await wiedergabeBeenden();
  await sitzungBeenden();
}

/**
 * «Überall abmelden» (eigene Konten): widerruft alle Geräte des Kontos, auch diesen Browser, und führt zur
 * Anmeldung. Scheitert der Widerruf, bleibt die Sitzung bestehen und der Fehler (`ApiFehler`) geht nach aussen.
 */
export async function ueberallAbmelden(): Promise<void> {
  await wiedergabeBeenden();
  await api.ueberallAbmelden();
  await sitzungBeenden();
}
