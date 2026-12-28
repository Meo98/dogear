// Text aus HTML (Beschreibungen aus ABS bzw. den Quellen): nie als HTML einsetzen, nur den Text zeigen.

/**
 * Reiner Text eines HTML-Schnipsels. DOMParser baut ein inertes Dokument: keine Skripte, keine
 * Bilder, keine Ereignis-Handler laufen. Das Ergebnis gehört als Text ins DOM, nie per {@html}.
 */
export function ohneHtml(s: string): string {
  if (!s) return '';
  return (new DOMParser().parseFromString(s, 'text/html').body.textContent ?? '').trim();
}
