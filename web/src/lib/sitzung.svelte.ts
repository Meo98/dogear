// Web-Sitzung: wer angemeldet ist und ob das schon geprüft wurde. Jede 401 der API meldet ab
// und führt zur Anmeldung, mit dem Weg zurück zur aktuellen Seite.
import { api, onAbgelaufen } from './api/api';
import { gehe, route, zielAus } from './router';
import { Speicherer } from '../lesen/speicherer';

export const sitzung: { benutzer: string | null; geprueft: boolean } = $state({
  benutzer: null,
  geprueft: false,
});

function angemeldet(benutzer: string) {
  sitzung.benutzer = benutzer;
  Speicherer.konto = benutzer;
  void Speicherer.nachreichen();
}

function zurAnmeldung() {
  if (route.ziel.seite === 'anmelden') return;
  gehe({ seite: 'anmelden' }, { zurueck: location.pathname + location.search });
}

onAbgelaufen(() => {
  sitzung.benutzer = null;
  zurAnmeldung();
});

/** Beim Start: besteht schon eine Sitzung? Sonst zur Anmeldung. */
export async function pruefen(): Promise<void> {
  try {
    angemeldet((await api.ich()).benutzer);
  } catch {
    // 401 hat schon zur Anmeldung geführt; sonst (Server weg) zeigt die Anmeldung den Fehler.
    sitzung.benutzer = null;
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

/** Meldet ab; auch wenn der Server nicht antwortet, ist die Sitzung hier zu Ende. */
export async function abmelden(): Promise<void> {
  try {
    await api.abmelden();
  } catch {
    // abgelaufen oder nicht erreichbar: lokal trotzdem abmelden.
  }
  sitzung.benutzer = null;
  Speicherer.konto = null;
  gehe({ seite: 'anmelden' }, undefined, true);
}
