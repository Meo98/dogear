import { describe, expect, it } from 'vitest';
import { Locator } from '@readium/shared';
import fixture from '../../../test/fixtures/locator-kotlin-verwandlung.json';
import { mitTextstelle, nahAmStart, ohneText, startLocator } from './readium';

const KAPITEL = 'OEBPS/380337140494991823_22367-h-0.htm.xhtml';

/** Locator, wie ihn der TS-Navigator in positionChanged meldet (Spike, Feld 4). */
const vomNavigator = () =>
  Locator.deserialize({
    href: KAPITEL,
    type: 'application/xhtml+xml',
    locations: { fragments: [], progression: 0.045454545454545456, totalProgression: 0.05172413793103448, position: 4 },
  })!;

describe('readium', () => {
  it('kotlinLocatorWirdUnveraendertGelesen', () => {
    const l = startLocator(JSON.stringify(fixture));
    expect(l).toBeDefined();
    expect(l!.href).toBe(KAPITEL);
    expect(l!.text?.highlight).toBe(fixture.text.highlight);
    // Wie Kotlin zurückgeschrieben: tief gleich dem Fixture.
    expect(mitTextstelle(l!, null)).toEqual(fixture);
    // serialize() selbst ergänzt nur ein leeres fragments.
    expect(l!.serialize()).toEqual({ ...fixture, locations: { fragments: [], ...fixture.locations } });
  });

  it('comicLocatorIgnoriert', () => {
    expect(startLocator('{"typ":"comic","seite":3}')).toBeUndefined();
    expect(startLocator('{"typ":"comic","href":"x","type":"t"}')).toBeUndefined();
    expect(startLocator('kaputt{')).toBeUndefined();
    expect(startLocator('null')).toBeUndefined();
    expect(startLocator(null)).toBeUndefined();
  });

  it('mitTextstelleBehaeltProgression', () => {
    const o = mitTextstelle(vomNavigator(), {
      href: KAPITEL,
      before: 'davor ',
      highlight: 'man atmete freier;',
      after: ' danach',
    });
    expect(o).toEqual({
      href: KAPITEL,
      type: 'application/xhtml+xml',
      locations: { progression: 0.045454545454545456, totalProgression: 0.05172413793103448, position: 4 },
      text: { before: 'davor ', highlight: 'man atmete freier;', after: ' danach' },
    });
    // Rundreise: so gespeichert, liest startLocator es wieder.
    expect(startLocator(JSON.stringify(o))!.text?.highlight).toBe('man atmete freier;');
  });

  it('fremderHrefKeineTextstelle', () => {
    const o = mitTextstelle(vomNavigator(), {
      href: 'OEBPS/wrap0000.xhtml',
      before: '',
      highlight: 'Umschlag',
      after: '',
    });
    expect(o.text).toBeUndefined();
    expect(o.href).toBe(KAPITEL);
  });
});

describe('Textlänge (C16)', () => {
  it('ueber300ZeichenOhneText', () => {
    const o = mitTextstelle(vomNavigator(), {
      href: KAPITEL,
      before: 'v'.repeat(100),
      highlight: 'h'.repeat(120),
      after: 'n'.repeat(81),
    });
    expect(o.text).toBeUndefined();
    expect(o.href).toBe(KAPITEL);
    const genau = mitTextstelle(vomNavigator(), {
      href: KAPITEL,
      before: 'v'.repeat(100),
      highlight: 'h'.repeat(120),
      after: 'n'.repeat(80),
    });
    expect(genau.text).toBeDefined();
  });
});

describe('Startsprung (C16)', () => {
  const positionen = Array.from({ length: 49 }, (_, i) =>
    Locator.deserialize({ href: KAPITEL, type: 'application/xhtml+xml', locations: { progression: i / 49 } })!,
  );
  const bei = (progression: number, href = KAPITEL) =>
    Locator.deserialize({ href, type: 'application/xhtml+xml', locations: { progression } })!;

  it('textInDerNaeheGewinnt', () => {
    const start = startLocator(JSON.stringify(fixture))!;
    expect(nahAmStart(start, bei(0.46), positionen)).toBe(true);
    expect(nahAmStart(start, bei(0.54), positionen)).toBe(true);
  });

  it('textWeitWegOderAndererHrefVerliert', () => {
    const start = startLocator(JSON.stringify(fixture))!;
    expect(nahAmStart(start, bei(0.1), positionen)).toBe(false);
    expect(nahAmStart(start, bei(0.5, 'OEBPS/wrap0000.xhtml'), positionen)).toBe(false);
    expect(nahAmStart(start, undefined, positionen)).toBe(false);
  });

  it('ohneProgressionNichtsZuPruefen', () => {
    const start = Locator.deserialize({ href: KAPITEL, type: 'application/xhtml+xml', locations: {}, text: { highlight: 'x' } })!;
    expect(nahAmStart(start, bei(0.9), positionen)).toBe(true);
  });

  it('ohneTextBehaeltAllesAndere', () => {
    const o = mitTextstelle(ohneText(startLocator(JSON.stringify(fixture))!), null);
    const { text: _t, ...rest } = fixture;
    expect(o).toEqual(rest);
  });
});
