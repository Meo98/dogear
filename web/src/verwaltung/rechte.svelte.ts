// Verwaltungsrechte des angemeldeten Kontos (aus seinen ABS-Rechten bzw. seinem eigenen Konto, vom Server abgeleitet).
// Ohne Rechte blendet die Oberfläche die Verwaltung aus; der Server prüft trotzdem jede Aktion. Dazu die
// Fähigkeiten des Servers (`faehigkeiten`): was er nicht meldet, zeigt die Oberfläche nicht (kein 503 im Alltag).
import { api } from '../lib/api/api';
import { ApiFehler } from '../lib/api/fehler';
import type { VerwaltungsRechte } from '../lib/api/modelle';

/** Keine Rechte, keine ABS-Adresse, keine Fähigkeiten (wie `VerwaltungsRechte.KEINE` in Kotlin). */
export const KEINE: VerwaltungsRechte = Object.freeze({
  admin: false,
  aendern: false,
  loeschen: false,
  hochladen: false,
  coverImBuchordner: false,
  absWebUrl: null,
  faehigkeiten: [],
});

export const verwaltung: { rechte: VerwaltungsRechte } = $state({ rechte: KEINE });

/** Zählt Laden und Zurücksetzen: eine Antwort von vor dem Abmelden zählt nicht mehr. */
let lauf = 0;

/** Netz, Zeitlimit, 5xx oder eine unlesbare Antwort: die Rechte sind unbekannt, nicht verweigert. */
function istLadefehler(e: unknown): boolean {
  if (!(e instanceof ApiFehler)) return true;
  if (e.art === 'nichtErreichbar') return true;
  return e.art === 'server' && (e.status == null || e.status >= 500);
}

/**
 * Lädt die Rechte; jeder Fehler heisst KEINE (ohne Meldung, die Verwaltung bleibt dann einfach aus).
 * Liefert false bei einem Ladefehler (Netz, 5xx), damit die Verwaltungsseite «Nochmals» statt
 * «Keine Berechtigung» zeigen kann; eine echte Antwort des Servers (auch 403) liefert true.
 */
export async function rechteLaden(): Promise<boolean> {
  const nr = ++lauf;
  let neu: VerwaltungsRechte;
  let geladen = true;
  try {
    const roh = await api.rechte();
    // Ein älterer Server (ABS-Betrieb vor Etappe 2) kennt `faehigkeiten` nicht: dann keine.
    const f: unknown = roh.faehigkeiten;
    neu = { ...roh, faehigkeiten: Array.isArray(f) ? f.filter((x): x is string => typeof x === 'string') : [] };
  } catch (e) {
    neu = KEINE;
    geladen = !istLadefehler(e);
  }
  if (nr === lauf) verwaltung.rechte = neu;
  return geladen;
}

/** Beim Abmelden: die Rechte des alten Kontos vergessen. */
export function rechteZuruecksetzen() {
  lauf++;
  verwaltung.rechte = KEINE;
}

/** Wie in den Global Constraints: «Verwaltung» bei admin, ändern oder löschen. */
export function irgendeinRecht(): boolean {
  const r = verwaltung.rechte;
  return r.admin || r.aendern || r.loeschen;
}

/** Meldet der Server die Fähigkeit `f` (Werte aus `FAEHIGKEIT`)? Ohne Anmeldung oder Feld nie. */
export function kann(f: string): boolean {
  return verwaltung.rechte.faehigkeiten.includes(f);
}

/**
 * Ziel für «In Audiobookshelf öffnen»: das Buch oder die Bibliotheks-Einstellungen (Scan) in der ABS-Weboberfläche.
 * null ohne `absWebUrl` oder wenn sie keine http(s)-Adresse ist.
 */
export function absLink(buchId?: string): string | null {
  const roh = verwaltung.rechte.absWebUrl;
  if (!roh) return null;
  let url: URL;
  try {
    url = new URL(roh);
  } catch {
    return null;
  }
  if (url.protocol !== 'https:' && url.protocol !== 'http:') return null;
  const basis = roh.replace(/\/+$/, '');
  return buchId != null ? `${basis}/item/${encodeURIComponent(buchId)}` : `${basis}/config/libraries`;
}

/**
 * Text für einen Fehler einer Verwaltungsaktion. Ein 403 heisst: ABS hat das Recht inzwischen entzogen;
 * dann werden die Rechte neu geladen (die Knöpfe verschwinden) und die Meldung ist «Keine Berechtigung».
 */
export function aktionsFehler(e: unknown, sonst: string): string {
  if (e instanceof ApiFehler && e.status === 403) {
    void rechteLaden();
    return 'Keine Berechtigung';
  }
  return e instanceof Error && e.message ? e.message : sonst;
}
