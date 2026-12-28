// Fortschritt-Regeln wie in der App (LocatorUmwandlung.kt, Doppelseiten.kt, ComicReaderViewModel.kt,
// DetailViewModel.vonVorn). `fertig` ist nur true oder null, nie false: ABS setzt ein fertiges Buch
// bei isFinished:false auf 0 zurück. Einziger Weg dorthin ist «von vorn» (vonVorn: true).
import type { FortschrittSetzen } from '../lib/api/modelle';

/** Ab diesem Gesamtfortschritt gilt ein EPUB als fertig gelesen. */
export const FERTIG_AB = 0.99;

/** Readium-Locator (als JSON) als ABS-Fortschritt: Anteil 0..1 und der Locator unverändert. */
export function epubSetzen(locatorJson: string, totalProgression: number): FortschrittSetzen {
  return {
    anteil: totalProgression,
    locator: locatorJson,
    fertig: totalProgression >= FERTIG_AB ? true : null,
  };
}

/** Comic-Locator: `{"typ":"comic","seite":n}` mit 0-basierter Seite. */
export function comicLocator(seite: number): string {
  return `{"typ":"comic","seite":${seite}}`;
}

/** Anteil 0..1; die erste Seite zählt schon als gelesen. */
export function comicAnteil(seite: number, anzahl: number): number {
  return (seite + 1) / anzahl;
}

/** Comic-Stand: fertig nur auf der letzten Seite, sonst null. */
export function comicSetzen(seite: number, anzahl: number): FortschrittSetzen {
  return {
    anteil: comicAnteil(seite, anzahl),
    locator: comicLocator(seite),
    fertig: seite === anzahl - 1 ? true : null,
  };
}

/** Seite aus einem gespeicherten Locator; kaputt, fremd (Readium) oder ausserhalb → 0. */
export function seiteAusLocator(json: string | null, anzahl: number): number {
  if (json == null) return 0;
  try {
    const o: unknown = JSON.parse(json);
    if (typeof o !== 'object' || o === null) return 0;
    const { typ, seite } = o as { typ?: unknown; seite?: unknown };
    if (typ !== 'comic' || typeof seite !== 'number' || !Number.isInteger(seite)) return 0;
    return seite >= 0 && seite < anzahl ? seite : 0;
  } catch {
    return 0;
  }
}

/**
 * «Von vorn beginnen» wie `DetailViewModel.vonVorn`: Hörbücher mit sekunden = 0. Eine bekannte
 * Dauer geht mit (wie `FortschrittSpeicher.ruecksetzen`); der Server reicht sie als ABS-duration weiter.
 */
export function vonVornSetzen(istHoerbuch: boolean, dauer?: number): FortschrittSetzen {
  const f: FortschrittSetzen = { anteil: 0, locator: null, sekunden: istHoerbuch ? 0 : null, vonVorn: true };
  if (dauer !== undefined) f.dauer = dauer;
  return f;
}
