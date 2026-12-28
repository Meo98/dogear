import { describe, expect, it } from 'vitest';
import { datum, groesse, prozent, restText, dauer } from './format';

describe('format', () => {
  it('restTextStundenMinuten', () => {
    // 10000 s, 20 % gehört: 8000 s = 133 min übrig.
    expect(restText(10000, 0.2)).toBe('2:13 h übrig');
    expect(restText(3600, 0.5)).toBe('30 min übrig');
    expect(restText(7200, 0)).toBe('2:00 h übrig');
    expect(restText(100, 1)).toBe('0 min übrig');
  });

  it('datumFormat', () => {
    // Die Tests laufen mit TZ=Europe/Zurich (vite.config.ts).
    expect(Intl.DateTimeFormat().resolvedOptions().timeZone).toBe('Europe/Zurich');
    // 23:30 UTC ist in Zürich schon der nächste Tag.
    expect(datum(Date.UTC(2026, 11, 27, 23, 30))).toBe('28.12.2026');
    expect(datum(Date.UTC(2025, 0, 5, 12, 0))).toBe('05.01.2025');
  });

  it('prozentGerundet', () => {
    // Abgerundet wie in der App (toInt), begrenzt auf 0..100.
    expect(prozent(0.379)).toBe('37 %');
    expect(prozent(0)).toBe('0 %');
    expect(prozent(0.999)).toBe('99 %');
    expect(prozent(1)).toBe('100 %');
    expect(prozent(1.2)).toBe('100 %');
    expect(prozent(-0.1)).toBe('0 %');
  });

  it('groesseKnapp', () => {
    expect(groesse(850_000)).toBe('850 kB');
    expect(groesse(12_345_678)).toBe('12.3 MB');
    expect(groesse(1_000_000)).toBe('1.0 MB');
  });

  it('dauerWieApp', () => {
    expect(dauer(12300)).toBe('3 h 25 min');
    expect(dauer(2700)).toBe('45 min');
    expect(dauer(3600)).toBe('1 h 0 min');
  });
});
