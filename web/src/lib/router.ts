// Kleiner History-Router: URL <-> Ziel, dazu der reaktive Zustand der aktuellen Route.
import { createSubscriber } from 'svelte/reactivity';

export type Ziel =
  | { seite: 'start' }
  | { seite: 'anmelden' }
  | { seite: 'bibliothek'; typ?: 'buecher' | 'hoerbuecher' }
  | { seite: 'suche'; q?: string }
  | { seite: 'verlauf'; reiter?: 'anfragen' }
  | { seite: 'genres' }
  | { seite: 'buch'; id: string }
  | { seite: 'fund' } // der Fund selbst liegt in history.state
  | { seite: 'lesen'; id: string }
  | { seite: 'hoeren'; id: string }
  | { seite: 'verwaltung' }
  | { seite: 'konto' }
  | { seite: 'unbekannt' };

// Buch-IDs nur aus diesen Zeichen, damit kein Pfad (../, %2F) in API-Aufrufe rutscht.
const BUCH_ID = /^[A-Za-z0-9_-]+$/;

const UNBEKANNT: Ziel = { seite: 'unbekannt' };

/** Liest das Ziel aus einer URL. Alles, was nicht passt, ist `unbekannt`. */
export function zielAus(url: URL): Ziel {
  // Rohe Segmente (nicht dekodiert): eine ID mit %-Kodierung fällt durch die Prüfung.
  const teile = url.pathname.split('/').slice(1);
  if (teile.length > 1 && teile[teile.length - 1] === '') teile.pop();
  const [erstes = '', zweites, ...rest] = teile;
  const p = url.searchParams;

  if (rest.length > 0) return UNBEKANNT;
  if (zweites === undefined) {
    switch (erstes) {
      case '':
        return { seite: 'start' };
      case 'anmelden':
        return { seite: 'anmelden' };
      case 'bibliothek': {
        const typ = p.get('typ');
        return typ === 'buecher' || typ === 'hoerbuecher'
          ? { seite: 'bibliothek', typ }
          : { seite: 'bibliothek' };
      }
      case 'suche': {
        const q = p.get('q');
        return q ? { seite: 'suche', q } : { seite: 'suche' };
      }
      case 'verlauf':
        return { seite: 'verlauf' };
      case 'genres':
        return { seite: 'genres' };
      case 'fund':
        return { seite: 'fund' };
      case 'verwaltung':
        return { seite: 'verwaltung' };
      case 'konto':
        return { seite: 'konto' };
    }
    return UNBEKANNT;
  }
  if (erstes === 'verlauf') {
    return zweites === 'anfragen' ? { seite: 'verlauf', reiter: 'anfragen' } : UNBEKANNT;
  }
  if (erstes === 'buch' || erstes === 'lesen' || erstes === 'hoeren') {
    return BUCH_ID.test(zweites) ? { seite: erstes, id: zweites } : UNBEKANNT;
  }
  return UNBEKANNT;
}

/** Baut den Pfad (mit Query) zu einem Ziel. */
export function pfadVon(z: Ziel): string {
  switch (z.seite) {
    case 'start':
    case 'unbekannt':
      return '/';
    case 'anmelden':
      return '/anmelden';
    case 'bibliothek':
      return z.typ ? `/bibliothek?${new URLSearchParams({ typ: z.typ })}` : '/bibliothek';
    case 'suche':
      return z.q ? `/suche?${new URLSearchParams({ q: z.q })}` : '/suche';
    case 'verlauf':
      return z.reiter === 'anfragen' ? '/verlauf/anfragen' : '/verlauf';
    case 'genres':
      return '/genres';
    case 'fund':
      return '/fund';
    case 'verwaltung':
      return '/verwaltung';
    case 'konto':
      return '/konto';
    case 'buch':
    case 'lesen':
    case 'hoeren':
      return `/${z.seite}/${encodeURIComponent(z.id)}`;
  }
}

// In history.state liegt ein Umschlag: `intern` sagt, ob vor diesem Eintrag ein Eintrag der App liegt
// (dann führt history.back() in der App zurück, C14), `daten` ist der Zustand der Seite (z. B. der Fund).
type Umschlag = { liber: 1; intern: boolean; daten: unknown };

function umschlag(state: unknown): Umschlag | null {
  return typeof state === 'object' && state !== null && (state as Umschlag).liber === 1 ? (state as Umschlag) : null;
}

/** Der Seitenzustand aus history.state; ein fremder Zustand (ohne Umschlag) zählt als null. */
const datenAus = (state: unknown): unknown => umschlag(state)?.daten ?? null;

// Aktueller Stand; Svelte erfährt Änderungen über createSubscriber (Runen-Reaktivität
// in einer normalen .ts-Datei).
let aktuell: { ziel: Ziel; zustand: unknown } = {
  ziel: zielAus(new URL(location.href)),
  zustand: datenAus(history.state),
};
let melden: (() => void) | undefined;
const abonnieren = createSubscriber((aktualisieren) => {
  melden = aktualisieren;
  return () => {
    melden = undefined;
  };
});

function setze(ziel: Ziel, zustand: unknown) {
  aktuell = { ziel, zustand };
  melden?.();
}

/** Die aktuelle Route, reaktiv in Komponenten und `$derived`/`$effect`. */
export const route: { readonly ziel: Ziel; readonly zustand: unknown } = {
  get ziel() {
    abonnieren();
    return aktuell.ziel;
  },
  get zustand() {
    abonnieren();
    return aktuell.zustand;
  },
};

/** Navigiert zu `z`. `zustand` landet in history.state (z. B. der Fund). */
export function gehe(z: Ziel, zustand?: unknown, ersetzen = false) {
  const daten = zustand ?? null;
  // Ersetzen behält, ob ein App-Eintrag davor liegt; ein neuer Eintrag hat immer einen.
  const intern = ersetzen ? (umschlag(history.state)?.intern ?? false) : true;
  const wert: Umschlag = { liber: 1, intern, daten };
  if (ersetzen) history.replaceState(wert, '', pfadVon(z));
  else history.pushState(wert, '', pfadVon(z));
  setze(z, daten);
}

/**
 * «Zurück» der Leser und des Players (C14): mit einem App-Eintrag davor einen Schritt zurück,
 * sonst (direkt geöffnete Adresse) ersetzend zu `ziel`, damit «Zurück» nie aus der App führt.
 */
export function zurueckOder(ziel: Ziel) {
  if (umschlag(history.state)?.intern) history.back();
  else gehe(ziel, undefined, true);
}

window.addEventListener('popstate', (e) => {
  setze(zielAus(new URL(location.href)), datenAus(e.state));
});
