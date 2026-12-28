// Textstelle für den Readium-Locator (`text`): die erste sichtbare Stelle eines Kapitels, gelesen mit
// der Caret-API an einem Punkt im Leser-iframe. Damit findet der Navigator (Web wie App) per
// TextQuoteAnchor genau diesen Satz wieder, auch wenn Schrift oder Fenstergrösse anders sind.

export type Textstelle = { href: string; before: string; highlight: string; after: string };

/** Höchstlänge der Stelle, sonst wird der ganze Satz genommen. */
const HIGHLIGHT_MAX = 120;
const VORHER = 40;
const NACHHER = 80;

/** Elemente, die einen eigenen Textblock bilden; vor/nach bleiben innerhalb davon. */
const BLOCK = new Set([
  'address', 'article', 'aside', 'blockquote', 'body', 'caption', 'dd', 'div', 'dl', 'dt', 'figcaption',
  'figure', 'footer', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'header', 'hr', 'li', 'main', 'nav', 'ol', 'p',
  'pre', 'section', 'table', 'td', 'th', 'tr', 'ul',
]);

/** Satzende: Punkt, Ausrufe-, Fragezeichen oder Auslassung, danach optional schliessende Zeichen. */
const SATZENDE = /[.!?…]+[»«"”“’'‹›)\]]*/g;

interface Treffer {
  node: Node;
  offset: number;
}

interface CaretDokument {
  caretPositionFromPoint?: (x: number, y: number) => { offsetNode: Node; offset: number } | null;
  caretRangeFromPoint?: (x: number, y: number) => Range | null;
}

function caret(doc: Document, x: number, y: number): Treffer | null {
  const d = doc as unknown as CaretDokument;
  if (typeof d.caretPositionFromPoint === 'function') {
    const p = d.caretPositionFromPoint.call(doc, x, y);
    if (p?.offsetNode) return { node: p.offsetNode, offset: p.offset };
  }
  if (typeof d.caretRangeFromPoint === 'function') {
    const r = d.caretRangeFromPoint.call(doc, x, y);
    if (r) return { node: r.startContainer, offset: r.startOffset };
  }
  return null;
}

/** Ein Treffer auf ein Element (z. B. Seitenrand) zeigt auf das Kind an `offset`: dessen erster Text. */
function textTreffer(t: Treffer, doc: Document): Treffer | null {
  if (t.node.nodeType === Node.TEXT_NODE) return t;
  const kind = t.node.childNodes[t.offset] ?? t.node.childNodes[t.node.childNodes.length - 1];
  if (!kind) return null;
  if (kind.nodeType === Node.TEXT_NODE) return { node: kind, offset: 0 };
  const w = doc.createTreeWalker(kind, NodeFilter.SHOW_TEXT);
  let n = w.nextNode();
  while (n && !n.textContent?.trim()) n = w.nextNode();
  return n ? { node: n, offset: 0 } : null;
}

function block(node: Node): Element | null {
  let e: Element | null = node.parentElement;
  while (e && !BLOCK.has(e.localName.toLowerCase())) e = e.parentElement;
  return e;
}

const leer = (c: string) => /\s/.test(c);

/**
 * Text des Blocks mit zusammengezogenem Leerraum und der Lage des Treffers darin. Führender Leerraum
 * fällt weg, Läufe von Leerraum werden zu einem Leerzeichen.
 */
function blockText(blockEl: Element, t: Treffer, doc: Document): { text: string; pos: number } {
  const w = doc.createTreeWalker(blockEl, NodeFilter.SHOW_TEXT);
  let text = '';
  let pos = -1;
  for (let n = w.nextNode(); n; n = w.nextNode()) {
    const roh = n.textContent ?? '';
    for (let i = 0; i <= roh.length; i++) {
      if (n === t.node && i === t.offset) pos = text.length;
      if (i === roh.length) break;
      const c = roh[i];
      if (leer(c)) {
        if (text.length > 0 && !text.endsWith(' ')) text += ' ';
      } else {
        text += c;
      }
    }
  }
  if (pos < 0) pos = 0;
  return { text, pos: Math.min(pos, text.length) };
}

/**
 * Stelle am Punkt `punkt` (Koordinaten im Dokument des Frames). `highlight` reicht vom Treffer (auf
 * den Wortanfang zurückgesetzt) bis zum nächsten Satzende, mindestens bis zum Ende des ersten Worts,
 * aber hart höchstens 120 Zeichen. `before`/`after` sind 40 bzw. 80 Zeichen im selben Blockelement.
 * Ohne Textknoten am Punkt: null.
 */
export function textstelle(doc: Document, href: string, punkt = { x: 16, y: 16 }): Textstelle | null {
  const roh = caret(doc, punkt.x, punkt.y);
  const t = roh && textTreffer(roh, doc);
  if (!t) return null;
  const b = block(t.node);
  if (!b) return null;
  const { text, pos } = blockText(b, t, doc);

  // Auf den Wortanfang zurück, Leerraum davor überspringen.
  let start = pos;
  while (start > 0 && !leer(text[start - 1])) start--;
  while (start < text.length && leer(text[start])) start++;
  if (start >= text.length) return null;

  // Ende des ersten Worts ist die Untergrenze.
  let wortEnde = start;
  while (wortEnde < text.length && !leer(text[wortEnde])) wortEnde++;

  SATZENDE.lastIndex = start;
  let ende = text.length;
  for (let m = SATZENDE.exec(text); m; m = SATZENDE.exec(text)) {
    const e = m.index + m[0].length;
    // Nur ein echtes Satzende: danach Leerraum oder Blockende (nicht «z.B.» mitten im Wort).
    if (e >= text.length || leer(text[e])) {
      ende = e;
      break;
    }
  }
  if (ende - start > HIGHLIGHT_MAX) {
    // Am letzten Wortende vor der Grenze kürzen.
    let k = start + HIGHLIGHT_MAX;
    while (k > start && !leer(text[k])) k--;
    ende = k > start ? k : start + HIGHLIGHT_MAX;
  }
  // Mindestens das erste Wort, aber auch dann nie über die Grenze (ein Wort ohne Leerraum kann länger sein).
  ende = Math.min(Math.max(ende, wortEnde), start + HIGHLIGHT_MAX);

  const highlight = text.slice(start, ende).trimEnd();
  return {
    href,
    before: text.slice(Math.max(0, start - VORHER), start),
    highlight,
    after: text.slice(start + highlight.length, start + highlight.length + NACHHER),
  };
}
