// Liest die Deklarationen einer Klassen-Regel aus dem kompilierten CSS einer Svelte-Komponente.
// jsdom kennt kein Layout; so lassen sich wenigstens die Regeln prüfen, die einen Überlauf verhindern.
import { compile } from 'svelte/compiler';

/** Deklarationen (`eigenschaft` → `wert`) der Regel, deren Selektor genau `klasse` ist (ohne Svelte-Hash). */
export function cssRegel(quelle: string, klasse: string): Record<string, string> {
  const css = compile(quelle, { filename: 'Komponente.svelte', css: 'external' }).css?.code ?? '';
  // Kommentare weg; Svelte hängt `.svelte-<hash>` bzw. `:where(.svelte-<hash>)` an, ohne Hash vergleichen.
  const ohneHash = css.replace(/\/\*[\s\S]*?\*\//g, '').replace(/:where\(\.svelte-[a-z0-9]+\)|\.svelte-[a-z0-9]+/g, '');
  const erg: Record<string, string> = {};
  for (const m of ohneHash.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (m[1].trim() !== klasse) continue;
    for (const d of m[2].split(';')) {
      const i = d.indexOf(':');
      if (i > 0) erg[d.slice(0, i).trim()] = d.slice(i + 1).trim();
    }
  }
  return erg;
}
