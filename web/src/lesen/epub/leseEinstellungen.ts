// Einstellungen des EPUB-Lesers wie LeseEinstellungen.kt der App: Schriftgrösse als Faktor
// (1.0 = Vorgabe des Buchs) und Thema. Dazu im Web die Wahl Blättern/Scrollen. Gilt für alle Bücher.

export type LeseThema = 'HELL' | 'SEPIA' | 'DUNKEL';

export type LeseEinstellungen = {
  schriftgroesse: number;
  thema: LeseThema;
  /** Fortlaufend scrollen statt blättern (nur Web; die App blättert immer). */
  scroll: boolean;
};

export const SCHRITT = 0.1;
export const MIN = 0.5;
export const MAX = 3.0;

const SCHLUESSEL = 'liber.lesen';

export const THEMEN: { wert: LeseThema; titel: string }[] = [
  { wert: 'HELL', titel: 'Hell' },
  { wert: 'SEPIA', titel: 'Sepia' },
  { wert: 'DUNKEL', titel: 'Dunkel' },
];

/** Farben der Readium-CSS-Themen (wie Theme.LIGHT/SEPIA/DARK im Kotlin-Toolkit). */
const FARBEN: Record<LeseThema, { backgroundColor: string; textColor: string }> = {
  HELL: { backgroundColor: '#FFFFFF', textColor: '#121212' },
  SEPIA: { backgroundColor: '#FAF4E8', textColor: '#121212' },
  DUNKEL: { backgroundColor: '#000000', textColor: '#FEFEFE' },
};

// Auf Zehntel runden, sonst wird aus 1.0 + 0.1 + 0.1 ein 1.2000000000000002.
const runden = (x: number) => Math.round(x * 10) / 10;
const begrenzt = (x: number) => Math.min(MAX, Math.max(MIN, x));

export const groesser = (e: LeseEinstellungen): LeseEinstellungen => ({
  ...e,
  schriftgroesse: begrenzt(runden(e.schriftgroesse + SCHRITT)),
});

export const kleiner = (e: LeseEinstellungen): LeseEinstellungen => ({
  ...e,
  schriftgroesse: begrenzt(runden(e.schriftgroesse - SCHRITT)),
});

/** Vorgabe: Schrift 1.0, Thema nach dem System (dunkel → Dunkel, sonst Hell), blättern. */
export function vorgabe(): LeseEinstellungen {
  const dunkel = typeof matchMedia === 'function' && matchMedia('(prefers-color-scheme: dark)').matches;
  return { schriftgroesse: 1, thema: dunkel ? 'DUNKEL' : 'HELL', scroll: false };
}

/** Gespeicherte Einstellungen; Kaputtes oder Fehlendes fällt auf die Vorgabe zurück. */
export function ladeEinstellungen(): LeseEinstellungen {
  const v = vorgabe();
  let o: Partial<Record<keyof LeseEinstellungen, unknown>>;
  try {
    o = JSON.parse(localStorage.getItem(SCHLUESSEL) ?? 'null') ?? {};
    if (typeof o !== 'object') return v;
  } catch {
    return v;
  }
  const g = o.schriftgroesse;
  return {
    schriftgroesse: typeof g === 'number' && Number.isFinite(g) ? begrenzt(runden(g)) : v.schriftgroesse,
    thema: THEMEN.some((t) => t.wert === o.thema) ? (o.thema as LeseThema) : v.thema,
    scroll: typeof o.scroll === 'boolean' ? o.scroll : v.scroll,
  };
}

export function speichereEinstellungen(e: LeseEinstellungen): void {
  try {
    localStorage.setItem(SCHLUESSEL, JSON.stringify(e));
  } catch {
    // Speicher voll oder gesperrt: gilt dann nur für diese Sitzung.
  }
}

/** Readium-Preferences (EpubPreferences) für den Navigator. */
export function alsPreferences(e: LeseEinstellungen) {
  return { fontSize: e.schriftgroesse, ...FARBEN[e.thema], scroll: e.scroll };
}
