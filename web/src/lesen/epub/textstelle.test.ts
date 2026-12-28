import { describe, expect, it } from 'vitest';
import { textstelle } from './textstelle';

const HREF = 'OEBPS/kapitel.xhtml';

/** Dokument aus HTML; die Caret-API zeigt auf den `n`-ten Textknoten mit Offset. */
function dokument(html: string, ziel?: { text: string; offset: number }): Document {
  const doc = new DOMParser().parseFromString(`<html><body>${html}</body></html>`, 'text/html');
  const stub = (doc as unknown as { caretPositionFromPoint: unknown });
  stub.caretPositionFromPoint = () => {
    if (!ziel) return null;
    const w = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT);
    for (let n = w.nextNode(); n; n = w.nextNode()) {
      const i = n.textContent!.indexOf(ziel.text);
      if (i >= 0) return { offsetNode: n, offset: i + ziel.offset };
    }
    return null;
  };
  return doc;
}

describe('textstelle', () => {
  it('nimmtSatzAbTreffer', () => {
    const doc = dokument(
      '<p>Erster Satz hier. Gregor versteckte sich sofort unter dem Kanapee. Danach kam die Schwester.</p>',
      { text: 'versteckte', offset: 3 },
    );
    expect(textstelle(doc, HREF)).toEqual({
      href: HREF,
      before: 'Erster Satz hier. Gregor ',
      highlight: 'versteckte sich sofort unter dem Kanapee.',
      after: ' Danach kam die Schwester.',
    });
  });

  it('kuerztLangeSaetzeAufHoechstens120ZeichenAmWortende', () => {
    const lang = Array.from({ length: 40 }, (_, i) => `wort${i}`).join(' ') + '.';
    const doc = dokument(`<p>${lang}</p>`, { text: 'wort0', offset: 0 });
    const s = textstelle(doc, HREF)!;
    expect(s.highlight.length).toBeLessThanOrEqual(120);
    expect(lang.startsWith(s.highlight)).toBe(true);
    expect(lang[s.highlight.length]).toBe(' ');
  });

  it('bleibtImBlock', () => {
    const doc = dokument(
      '<p>Absatz davor endet hier.</p><p>Nur dieser <em>Absatz</em> zählt</p><p>Absatz danach.</p>',
      { text: 'dieser', offset: 0 },
    );
    expect(textstelle(doc, HREF)).toEqual({
      href: HREF,
      before: 'Nur ',
      highlight: 'dieser Absatz zählt',
      after: '',
    });
  });

  it('ohneTrefferNull', () => {
    expect(textstelle(dokument('<p>Text</p>'), HREF)).toBeNull();
    // Treffer auf ein Element ohne Text
    const doc = new DOMParser().parseFromString('<html><body><p></p></body></html>', 'text/html');
    (doc as unknown as { caretPositionFromPoint: unknown }).caretPositionFromPoint = () => ({
      offsetNode: doc.querySelector('p'),
      offset: 0,
    });
    expect(textstelle(doc, HREF)).toBeNull();
  });

  it('caretRangeFromPointAlsRueckfall', () => {
    const doc = new DOMParser().parseFromString('<html><body><p>Ein Satz.</p></body></html>', 'text/html');
    const text = doc.querySelector('p')!.firstChild!;
    (doc as unknown as { caretRangeFromPoint: unknown }).caretRangeFromPoint = () => {
      const r = doc.createRange();
      r.setStart(text, 0);
      return r;
    };
    expect(textstelle(doc, HREF)?.highlight).toBe('Ein Satz.');
  });

  it('leerraumZusammengezogen', () => {
    const doc = dokument('<p>\n  Vorher   steht\n etwas.\n   Gregor\n   versteckte   sich.\n</p>', {
      text: 'Gregor',
      offset: 0,
    });
    expect(textstelle(doc, HREF)).toEqual({
      href: HREF,
      before: 'Vorher steht etwas. ',
      highlight: 'Gregor versteckte sich.',
      after: ' ',
    });
  });

  it('langesWortHartAuf120Gekappt', () => {
    // Ein «Wort» ohne Leerraum (URL, Formel) ist länger als die Grenze: trotzdem höchstens 120.
    const wort = 'x'.repeat(500);
    const doc = dokument(`<p>${wort} Rest.</p>`, { text: 'xxx', offset: 0 });
    const s = textstelle(doc, HREF)!;
    expect(s.highlight).toBe('x'.repeat(120));
    expect(s.before.length + s.highlight.length + s.after.length).toBeLessThanOrEqual(300);
  });
});

