import { describe, expect, it } from 'vitest';
import { dauerVon, gesamtVon, kapitelBei, spurBei } from './zeitachse';
import type { Kapitel, Spur } from '../lib/api/modelle';

// Werte wie ZeitachseTest.kt der App.
const spuren: Spur[] = [
  { index: 0, start: 0, dauer: 100, mime: 'audio/mpeg' },
  { index: 1, start: 100, dauer: 100, mime: 'audio/mpeg' },
  { index: 2, start: 200, dauer: 100, mime: 'audio/mpeg' },
];
const kapitel: Kapitel[] = [
  { index: 0, titel: 'Eins', start: 0, ende: 50 },
  { index: 1, titel: 'Zwei', start: 50, ende: 180 },
  { index: 2, titel: 'Drei', start: 180, ende: 300 },
];

describe('zeitachse', () => {
  it('spurUndOffset', () => {
    expect(dauerVon(spuren)).toBe(300);
    expect(spurBei(spuren, 0)).toEqual({ index: 0, offset: 0 });
    expect(spurBei(spuren, 99.9)).toEqual({ index: 0, offset: 99.9 });
    expect(spurBei(spuren, 250.25)).toEqual({ index: 2, offset: 50.25 });
    // Ausserhalb des Buchs: auf Anfang bzw. Ende der letzten Spur begrenzt.
    expect(spurBei(spuren, -5)).toEqual({ index: 0, offset: 0 });
    expect(spurBei(spuren, 400)).toEqual({ index: 2, offset: 100 });
    for (const x of [0, 0.001, 42.5, 99.9, 100, 100.001, 199.999, 200, 250.25, 300]) {
      const { index, offset } = spurBei(spuren, x);
      expect(gesamtVon(spuren, index, offset)).toBeCloseTo(x, 9);
    }
    expect(spurBei([], 10)).toEqual({ index: 0, offset: 0 });
    expect(gesamtVon(spuren, 7, 3)).toBe(0);
  });

  it('grenzeGehoertZurNaechstenSpur', () => {
    expect(spurBei(spuren, 100)).toEqual({ index: 1, offset: 0 });
    expect(spurBei(spuren, 200)).toEqual({ index: 2, offset: 0 });
    // Nur das Buchende bleibt in der letzten Spur.
    expect(spurBei(spuren, 300)).toEqual({ index: 2, offset: 100 });
  });

  it('kapitelBeiZeit', () => {
    expect(kapitelBei(kapitel, 0)?.titel).toBe('Eins');
    expect(kapitelBei(kapitel, 49.999)?.titel).toBe('Eins');
    expect(kapitelBei(kapitel, 50)?.titel).toBe('Zwei');
    expect(kapitelBei(kapitel, 180)?.titel).toBe('Drei');
    // Letzter Rand und darüber hinaus gehören zum letzten Kapitel, davor zum ersten.
    expect(kapitelBei(kapitel, 300)?.titel).toBe('Drei');
    expect(kapitelBei(kapitel, 1000)?.titel).toBe('Drei');
    expect(kapitelBei(kapitel, -1)?.titel).toBe('Eins');
    expect(kapitelBei([], 10)).toBeNull();
  });
});
