// Readium-Anbindung des EPUB-Lesers: Publikation über den Liber-Proxy laden, gespeicherten Locator
// lesen und den Locator zum Speichern um die Textstelle ergänzen. Nur EpubLeser.svelte importiert
// diese Datei, und der wird per import() geladen: Readium landet so in einem eigenen Bündel.
import { HttpFetcher, Locator, Manifest, Publication } from '@readium/shared';
import type { Textstelle } from './textstelle';

/** Manifest liess sich nicht laden; `status` ist der HTTP-Status oder 0 (Netz weg, kaputt). */
export class PublikationFehler extends Error {
  constructor(readonly status: number) {
    super(`Publikation nicht ladbar (${status})`);
  }
}

/**
 * Lädt die Readium-Web-Publikation. `self` zeigt auf die eigene Proxy-Adresse, alle Ressourcen
 * (Kapitel, positions.json) lädt Readium relativ dazu, mit dem Sitzungscookie.
 */
export async function publikationLaden(manifestUrl: string): Promise<Publication> {
  const url = new URL(manifestUrl, location.href).toString();
  let antwort: Response;
  try {
    antwort = await fetch(url, { credentials: 'same-origin', headers: { Accept: 'application/json' } });
  } catch {
    throw new PublikationFehler(0);
  }
  if (!antwort.ok) throw new PublikationFehler(antwort.status);
  let manifest: Manifest | undefined;
  try {
    manifest = Manifest.deserialize(await antwort.json());
  } catch {
    manifest = undefined;
  }
  if (!manifest) throw new PublikationFehler(0);
  manifest.setSelfLink(url);
  return new Publication({ manifest, fetcher: new HttpFetcher(undefined, url) });
}

/** Gespeicherter Locator (ABS ebookLocation); kaputt, leer oder Comic-Locator → undefined. */
export function startLocator(json: string | null): Locator | undefined {
  if (json == null) return undefined;
  try {
    const o: unknown = JSON.parse(json);
    if (typeof o !== 'object' || o === null || 'typ' in o) return undefined;
    return Locator.deserialize(o);
  } catch {
    return undefined;
  }
}

/**
 * Locator als JSON-Objekt wie `Locator.toJSON()` in Kotlin, dazu die Textstelle, wenn sie zum
 * selben Kapitel gehört. Ein leeres `fragments` fällt weg (Kotlin schreibt es auch nicht); alle
 * anderen Felder bleiben, wie der Navigator sie liefert.
 */
/** Höchstlänge von before + highlight + after (C16). */
const TEXT_MAX = 300;

export function mitTextstelle(locator: Locator, stelle: Textstelle | null): Record<string, unknown> {
  const o = locator.serialize() as Record<string, unknown>;
  const loc = o.locations as Record<string, unknown> | undefined;
  if (loc && Array.isArray(loc.fragments) && loc.fragments.length === 0) delete loc.fragments;
  // C16: mehr als 300 Zeichen Text gehen nicht mit (wie die App); dann zählt nur die progression.
  const laenge = stelle ? stelle.before.length + stelle.highlight.length + stelle.after.length : 0;
  if (stelle && stelle.href === locator.href && laenge <= TEXT_MAX) {
    o.text = { before: stelle.before, highlight: stelle.highlight, after: stelle.after };
  }
  return o;
}

/** Derselbe Locator ohne `text`: Readium springt dann nur nach `progression`. */
export function ohneText(locator: Locator): Locator {
  const o = locator.serialize() as Record<string, unknown>;
  delete o.text;
  return Locator.deserialize(o)!;
}

/**
 * C16: Hat der Startsprung per Textstelle in der Nähe der gespeicherten `progression` geendet?
 * Die App speichert als Text das erste sichtbare Element; kommt derselbe Text anderswo im Kapitel
 * vor, soll er nicht gewinnen. Nah heisst: gleiches Kapitel und höchstens 3 Positionen (bzw. 5 %
 * des Kapitels) entfernt. Ohne gespeicherte `progression` gibt es nichts zu prüfen.
 */
export function nahAmStart(start: Locator, ergebnis: Locator | undefined, positionen: Locator[]): boolean {
  const soll = start.locations?.progression;
  if (soll === undefined) return true;
  if (!ergebnis || ergebnis.href !== start.href) return false;
  const ist = ergebnis.locations?.progression;
  if (ist === undefined) return false;
  const imKapitel = positionen.filter((p) => p.href === start.href).length;
  const toleranz = Math.max(0.05, imKapitel > 0 ? 3 / imKapitel : 0);
  return Math.abs(ist - soll) <= toleranz;
}
