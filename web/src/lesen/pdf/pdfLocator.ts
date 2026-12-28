// PDF-Locator genau wie der Kotlin-PDF-Navigator (Readium 3.1.2, Spike-Notiz Feld 8, Ruling C4):
// href "publication.pdf", fragments ["page=N"], position N (1-basiert),
// progression = totalProgression = (N-1)/Seiten. Dazu `liberSeitenAnteil` (wie weit die Seite oben
// aus dem Bild gescrollt ist), das Kotlin in otherLocations mitführt und beim Zurückschreiben vorne lässt.
import type { FortschrittSetzen } from '../../lib/api/modelle';

/** Href, den die App für eine einzelne PDF-Datei schreibt (`ResourceAsset.toContainer()`). */
export const PDF_HREF = 'publication.pdf';

const auf3 = (x: number) => Math.round(x * 1000) / 1000;
const klemme = (x: number, min: number, max: number) => Math.min(max, Math.max(min, x));

/** Readium-Locator für Seite `seite` (1-basiert) von `seiten`, in der Schlüsselreihenfolge von Kotlin. */
export function pdfLocator(seite: number, seiten: number, seitenAnteil: number, href: string = PDF_HREF): object {
  const gesamt = seiten > 0 ? (seite - 1) / seiten : 0;
  return {
    href,
    type: 'application/pdf',
    locations: {
      liberSeitenAnteil: auf3(klemme(seitenAnteil, 0, 1)),
      fragments: [`page=${seite}`],
      progression: gesamt,
      position: seite,
      totalProgression: gesamt,
    },
  };
}

/** C4: ein PDF ist fertig, sobald die letzte Seite erreicht ist (nicht ab 0.99). */
export function pdfSetzen(seite: number, seiten: number, seitenAnteil: number, href: string = PDF_HREF): FortschrittSetzen {
  const loc = pdfLocator(seite, seiten, seitenAnteil, href) as { locations: { totalProgression: number } };
  return {
    anteil: loc.locations.totalProgression,
    locator: JSON.stringify(loc),
    fertig: seiten > 0 && seite >= seiten ? true : null,
  };
}

/** Seite aus dem Fragment `page=N` (Readium: `page` geht vor `position`). */
function seiteAusFragmenten(f: unknown): number | null {
  if (!Array.isArray(f)) return null;
  for (const x of f) {
    const m = typeof x === 'string' ? /^page=(\d+)$/.exec(x) : null;
    if (m) return Number(m[1]);
  }
  return null;
}

/**
 * Startstelle aus einem gespeicherten Locator (Web oder App). Wie `go()` in Kotlin gilt `page=N` vor
 * `position`; die Seite wird auf 1..seiten begrenzt. Ohne `liberSeitenAnteil` (Locator der App) beginnt
 * die Seite oben. Der Href bleibt erhalten, damit das Speichern den Locator der App nicht umschreibt.
 */
export function pdfStart(
  json: string | null,
  seiten: number,
): { seite: number; seitenAnteil: number; href: string | null } {
  const leer = { seite: 1, seitenAnteil: 0, href: PDF_HREF };
  if (json == null) return leer;
  let o: unknown;
  try {
    o = JSON.parse(json);
  } catch {
    return leer;
  }
  if (typeof o !== 'object' || o === null) return leer;
  const { href, locations } = o as { href?: unknown; locations?: unknown };
  const l = (typeof locations === 'object' && locations !== null ? locations : {}) as Record<string, unknown>;
  const roh = seiteAusFragmenten(l.fragments) ?? (typeof l.position === 'number' ? l.position : null) ?? 1;
  const seite = klemme(Math.round(roh), 1, Math.max(1, seiten));
  const anteil = typeof l.liberSeitenAnteil === 'number' && Number.isFinite(l.liberSeitenAnteil) ? l.liberSeitenAnteil : 0;
  return {
    seite,
    seitenAnteil: klemme(anteil, 0, 1),
    href: typeof href === 'string' && href !== '' ? href : PDF_HREF,
  };
}
