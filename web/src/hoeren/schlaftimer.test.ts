import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RAMPE_MS, SCHLAFTIMER_MINUTEN, Schlaftimer } from './schlaftimer';

function aufbau() {
  const s = { stopps: 0, lautstaerken: [] as number[] };
  const t = new Schlaftimer(
    () => s.stopps++,
    (v) => s.lautstaerken.push(v),
    () => Date.now(),
  );
  return { s, t };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

describe('schlaftimer', () => {
  it('minutenPausiert', () => {
    expect(SCHLAFTIMER_MINUTEN).toEqual([15, 30, 45, 60]);
    expect(RAMPE_MS).toBe(10_000);
    const { s, t } = aufbau();
    t.minuten(15);
    expect(t.aktiv).toBe(true);
    vi.advanceTimersByTime(15 * 60_000 - 11_000);
    // Bis 10 s vor Schluss volle Lautstärke: nichts gesetzt.
    expect(s.lautstaerken).toEqual([]);
    vi.advanceTimersByTime(10_000);
    expect(s.stopps).toBe(0);
    expect(t.restMs).toBe(1_000);
    // Über die letzten 10 s leiser.
    expect(s.lautstaerken.length).toBeGreaterThan(0);
    expect([...s.lautstaerken].sort((a, b) => b - a)).toEqual(s.lautstaerken);
    expect(s.lautstaerken[0]).toBeLessThan(1);
    expect(s.lautstaerken[0]).toBeGreaterThan(0.8);
    vi.advanceTimersByTime(1_500);
    expect(s.stopps).toBe(1);
    expect(s.lautstaerken.at(-2)).toBe(0);
    expect(s.lautstaerken.at(-1)).toBe(1);
    expect(t.restMs).toBeNull();
    expect(t.aktiv).toBe(false);
    // Danach bleibt es ruhig.
    vi.advanceTimersByTime(60_000);
    expect(s.stopps).toBe(1);
  });

  it('kapitelendePausiert', () => {
    const { s, t } = aufbau();
    t.kapitelende(100);
    expect(t.kapitelendeAktiv).toBe(true);
    t.positionGeaendert(40, 100);
    expect(t.restMs).toBe(60_000);
    // Sprung ins spätere Kapitel: das Ziel wandert mit.
    t.positionGeaendert(150, 300);
    expect(t.restMs).toBe(150_000);
    // Sprung zurück ins frühere Kapitel.
    t.positionGeaendert(10, 100);
    expect(t.restMs).toBe(90_000);
    t.positionGeaendert(95, 100);
    expect(s.lautstaerken.at(-1)).toBeLessThan(1);
    expect(s.stopps).toBe(0);
    // Ende erreicht, auch wenn die Meldung erst im nächsten Kapitel landet.
    t.positionGeaendert(99.8, 100);
    t.positionGeaendert(100.3, 300);
    expect(s.stopps).toBe(1);
    expect(t.kapitelendeAktiv).toBe(false);
    expect(s.lautstaerken.at(-1)).toBe(1);
  });

  it('abbrechen', () => {
    const { s, t } = aufbau();
    const aenderungen = vi.fn();
    t.beiAenderung = aenderungen;
    t.minuten(1);
    vi.advanceTimersByTime(55_000);
    // Mitten in der Rampe: «aus» stellt die Lautstärke zurück.
    expect(s.lautstaerken.at(-1)).toBeLessThan(1);
    t.aus();
    expect(s.lautstaerken.at(-1)).toBe(1);
    expect(t.restMs).toBeNull();
    expect(t.aktiv).toBe(false);
    expect(aenderungen).toHaveBeenCalled();
    vi.advanceTimersByTime(120_000);
    expect(s.stopps).toBe(0);

    t.kapitelende(100);
    t.aus();
    t.positionGeaendert(100.5, 100);
    expect(s.stopps).toBe(0);
    expect(t.kapitelendeAktiv).toBe(false);
  });
});
