import { describe, expect, it } from 'vitest';
import { pdfLocator, pdfSetzen, pdfStart } from './pdfLocator';

describe('pdfLocator', () => {
  it('formatWieKotlin', () => {
    // Beispiel aus der Spike-Notiz (Feld 8) für Seite 3 von 10, dazu liberSeitenAnteil.
    const kotlin = JSON.parse(
      '{"href":"publication.pdf","type":"application/pdf","locations":{"fragments":["page=3"],"progression":0.2,"position":3,"totalProgression":0.2}}',
    );
    kotlin.locations.liberSeitenAnteil = 0.25;
    expect(pdfLocator(3, 10, 0.25, 'publication.pdf')).toStrictEqual(kotlin);
    // Unbekannte Schlüssel stehen wie in Kotlins Locations.toJSON() vorne.
    expect(Object.keys((pdfLocator(3, 10, 0, 'publication.pdf') as { locations: object }).locations)).toEqual([
      'liberSeitenAnteil',
      'fragments',
      'progression',
      'position',
      'totalProgression',
    ]);
  });

  it('seitenAnteilAufDreiStellen', () => {
    const l = pdfLocator(1, 4, 0.123456, 'publication.pdf') as { locations: { liberSeitenAnteil: number } };
    expect(l.locations.liberSeitenAnteil).toBe(0.123);
  });

  it('kotlinLocatorOhneSeitenAnteilStartetSeitenanfang', () => {
    const app =
      '{"href":"publication.pdf","type":"application/pdf","locations":{"fragments":["page=7"],"progression":0.6,"position":7,"totalProgression":0.6}}';
    expect(pdfStart(app, 10)).toEqual({ seite: 7, seitenAnteil: 0, href: 'publication.pdf' });
    // Nur position (ohne Fragment) reicht auch; page= geht vor position (wie Kotlins go()).
    expect(pdfStart('{"href":"publication.pdf","locations":{"position":4}}', 10).seite).toBe(4);
    expect(pdfStart('{"href":"publication.pdf","locations":{"fragments":["page=5"],"position":4}}', 10).seite).toBe(5);
    // Web-Locator mit Anteil.
    expect(pdfStart(JSON.stringify(pdfLocator(2, 10, 0.5, 'publication.pdf')), 10)).toEqual({
      seite: 2,
      seitenAnteil: 0.5,
      href: 'publication.pdf',
    });
  });

  it('hrefBleibtErhalten', () => {
    const fremd = '{"href":"/irgendwo/Buch.pdf","type":"application/pdf","locations":{"fragments":["page=2"],"position":2}}';
    const start = pdfStart(fremd, 10);
    expect(start.href).toBe('/irgendwo/Buch.pdf');
    const neu = JSON.parse(pdfSetzen(3, 10, 0, start.href!).locator!);
    expect(neu.href).toBe('/irgendwo/Buch.pdf');
    // Ohne gespeicherten Locator der Href der App.
    expect(pdfStart(null, 10)).toEqual({ seite: 1, seitenAnteil: 0, href: 'publication.pdf' });
    expect(pdfStart('kaputt', 10)).toEqual({ seite: 1, seitenAnteil: 0, href: 'publication.pdf' });
    expect(pdfStart('{"typ":"comic","seite":3}', 10)).toEqual({ seite: 1, seitenAnteil: 0, href: 'publication.pdf' });
  });

  it('letzteSeiteUntenFertig', () => {
    // C4: fertig, sobald die letzte Seite erreicht ist; anteil = totalProgression wie Kotlin.
    expect(pdfSetzen(10, 10, 0.95, 'publication.pdf')).toEqual({
      anteil: 0.9,
      locator: JSON.stringify(pdfLocator(10, 10, 0.95, 'publication.pdf')),
      fertig: true,
    });
    expect(pdfSetzen(10, 10, 0, 'publication.pdf').fertig).toBe(true);
    expect(pdfSetzen(9, 10, 1, 'publication.pdf').fertig).toBeNull();
    // Nicht schon ab 0.99: Seite 199 von 200 (totalProgression 0.99) ist nicht fertig.
    expect(pdfSetzen(199, 200, 0.5, 'publication.pdf').fertig).toBeNull();
    expect(pdfSetzen(200, 200, 0, 'publication.pdf').fertig).toBe(true);
  });

  it('seiteBegrenzt', () => {
    const loc = (n: number) => `{"href":"publication.pdf","locations":{"fragments":["page=${n}"],"position":${n}}}`;
    expect(pdfStart(loc(50), 10).seite).toBe(10);
    expect(pdfStart(loc(0), 10).seite).toBe(1);
    expect(pdfStart('{"href":"publication.pdf","locations":{"position":-3,"liberSeitenAnteil":7}}', 10)).toEqual({
      seite: 1,
      seitenAnteil: 1,
      href: 'publication.pdf',
    });
  });
});
