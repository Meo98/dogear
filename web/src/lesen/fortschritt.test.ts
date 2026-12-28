import { describe, expect, it } from 'vitest';
import {
  FERTIG_AB,
  comicAnteil,
  comicLocator,
  comicSetzen,
  epubSetzen,
  seiteAusLocator,
  vonVornSetzen,
} from './fortschritt';

// Werte wie in den App-Tests (DoppelseitenTest, ComicReaderViewModelTest, LocatorTest, DetailViewModel).
describe('fortschritt', () => {
  it('comicLetzteSeiteFertig', () => {
    const f = comicSetzen(9, 10);
    expect(f.fertig).toBe(true);
    expect(f.anteil).toBe(1.0);
    expect(f.locator).toBe('{"typ":"comic","seite":9}');
  });

  it('comicSonstFertigNull', () => {
    const f = comicSetzen(5, 50);
    expect(f.fertig).toBeNull();
    expect(f.anteil).toBe(6 / 50);
    expect(f.locator).toBe(comicLocator(5));
    expect(comicLocator(7)).toBe('{"typ":"comic","seite":7}');
    expect(comicAnteil(4, 10)).toBe(0.5);
  });

  it('epubAb099Fertig', () => {
    expect(FERTIG_AB).toBe(0.99);
    expect(epubSetzen('{"href":"ende.xhtml"}', 0.99).fertig).toBe(true);
    expect(epubSetzen('{"href":"ende.xhtml"}', 1.0).fertig).toBe(true);
    expect(epubSetzen('{"href":"ende.xhtml"}', 0.989).fertig).toBeNull();
    const mitte = epubSetzen('{"href":"kap3.xhtml"}', 0.27);
    expect(mitte).toEqual({ anteil: 0.27, locator: '{"href":"kap3.xhtml"}', fertig: null });
  });

  it('nieFertigFalse', () => {
    // ABS setzt ein fertiges Buch bei isFinished:false auf 0 zurück; nur «von vorn» darf das.
    const alle = [
      ...[0, 0.5, 0.98, 0.989, 0.99, 1].map((tp) => epubSetzen('{}', tp)),
      ...[0, 1, 5, 9].map((s) => comicSetzen(s, 10)),
      vonVornSetzen(true),
      vonVornSetzen(false),
    ];
    for (const f of alle) expect(f.fertig).not.toBe(false);
  });

  it('seiteAusFremdemLocatorNull', () => {
    expect(seiteAusLocator('{"typ":"comic","seite":3}', 10)).toBe(3);
    // Readium-Locator, kaputtes JSON, ausserhalb, fehlend → Seite 0.
    expect(seiteAusLocator('{"href":"kap.xhtml","locations":{"progression":0.4}}', 10)).toBe(0);
    expect(seiteAusLocator('{kein json', 10)).toBe(0);
    expect(seiteAusLocator('{"typ":"comic","seite":10}', 10)).toBe(0);
    expect(seiteAusLocator('{"typ":"comic","seite":-1}', 10)).toBe(0);
    expect(seiteAusLocator('{"typ":"comic","seite":"x"}', 10)).toBe(0);
    expect(seiteAusLocator('null', 10)).toBe(0);
    expect(seiteAusLocator(null, 10)).toBe(0);
  });

  it('vonVornHoerbuchSekundenNull', () => {
    expect(vonVornSetzen(true)).toEqual({ anteil: 0, locator: null, sekunden: 0, vonVorn: true });
    expect(vonVornSetzen(false)).toEqual({ anteil: 0, locator: null, sekunden: null, vonVorn: true });
    // Mit bekannter Dauer geht sie mit (wie FortschrittSpeicher.ruecksetzen).
    expect(vonVornSetzen(true, 3600.5)).toEqual({ anteil: 0, locator: null, sekunden: 0, dauer: 3600.5, vonVorn: true });
  });
});
