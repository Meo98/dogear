// Text aus HTML (Beschreibungen aus ABS bzw. den Quellen): nie als HTML einsetzen, nur den Text zeigen.

/**
 * Reiner Text eines HTML-Schnipsels. DOMParser baut ein inertes Dokument: keine Skripte, keine
 * Bilder, keine Ereignis-Handler laufen. Das Ergebnis gehört als Text ins DOM, nie per {@html}.
 */
export function ohneHtml(s: string): string {
  if (!s) return '';
  const doc = new DOMParser().parseFromString(s, 'text/html');
  // Quelltext von Skripten und Stilen (und noscript-Ersatz) ist kein Text: samt Inhalt weg.
  for (const el of doc.body.querySelectorAll('script, style, noscript, template')) el.remove();
  return (doc.body.textContent ?? '').trim();
}
