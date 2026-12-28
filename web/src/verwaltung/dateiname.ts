// «Titel aus Dateinamen»: Regel wie `siehtWieDateinameAus` im Server (verwaltung/Regeln.kt), dazu die Bereinigung.

const DATEI_ENDUNGEN = ['.epub', '.pdf', '.cbr', '.cbz', '.mp3', '.m4b', '.m4a'];

/** Sieht der rohe Titel wie ein Dateiname aus? `_` ohne Leerzeichen, Buch-/Audio-Endung oder ≥ 2 Trenner `_.-` ohne Leerzeichen. */
export function siehtWieDateinameAus(titel: string): boolean {
  const t = titel.trim();
  const ohneLeerzeichen = !t.includes(' ');
  const trenner = [...t].filter((c) => '_.-'.includes(c)).length;
  return (
    (ohneLeerzeichen && t.includes('_')) ||
    DATEI_ENDUNGEN.some((e) => t.toLowerCase().endsWith(e)) ||
    (ohneLeerzeichen && trenner >= 2)
  );
}

/** Unterstriche zu Leerzeichen, Mehrfach-Leerzeichen zusammen, Endung weg. */
export function bereinigterTitel(titel: string): string {
  let t = titel.trim();
  const endung = DATEI_ENDUNGEN.find((e) => t.toLowerCase().endsWith(e));
  if (endung) t = t.slice(0, -endung.length);
  return t.replaceAll('_', ' ').replace(/ {2,}/g, ' ').trim();
}
