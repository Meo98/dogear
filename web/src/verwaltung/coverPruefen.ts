// Vorprüfung eines Covers vor dem Upload, mit denselben Grenzen und Texten wie der Server (413/415).
// Der Server prüft trotzdem selbst (Magic Bytes, gezählte Länge); das hier spart nur den Umweg.

/** Wie `MAX_COVER_BYTES` am Server: 10 MiB. */
export const MAX_COVER_BYTES = 10 * 1024 * 1024;

export const COVER_ZU_GROSS = 'Cover zu gross (höchstens 10 MB)';
export const COVER_FALSCHER_TYP = 'Nur JPEG, PNG oder WebP';

/** Was ABS als Cover kennt (`globals.SupportedImageTypes`). */
const TYPEN = new Set(['image/jpeg', 'image/png', 'image/webp']);
/** Ohne MIME-Typ (manche Browser bei unbekannten Dateien) zählt die Endung. */
const ENDUNG = /\.(jpe?g|png|webp)$/i;

/** Fehlertext für ein ungeeignetes Cover oder null, wenn es hochgeladen werden darf. */
export function coverPruefen(datei: File): string | null {
  const typOk = datei.type ? TYPEN.has(datei.type) : ENDUNG.test(datei.name);
  if (!typOk) return COVER_FALSCHER_TYP;
  if (datei.size > MAX_COVER_BYTES) return COVER_ZU_GROSS;
  return null;
}
