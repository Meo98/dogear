import { describe, expect, it } from 'vitest';
import {
  FREMD_ABWEICHUNG_S,
  HoerFortschritt,
  PAUSE_PRUEFEN_AB_MS,
  SCHLUSS_S,
  SPEICHER_ABSTAND_MS,
  START_SCHUTZ_MS,
  fremdeSekunden,
  startSekunden,
} from './hoerFortschritt';
import type { Fortschritt, FortschrittSetzen } from '../lib/api/modelle';

// Werte wie HoerFortschrittTest.kt der App.
const stand = (sekunden: number | null, fertig = false): Fortschritt => ({
  buchId: 'b',
  anteil: 0,
  locator: null,
  fertig,
  aktualisiert: 2000,
  sekunden,
});

/** Speicherer mit Testuhr; `fehlschlagen` lässt die nächsten Aufrufe scheitern. */
function aufbau(startSek?: number) {
  const gespeichert: FortschrittSetzen[] = [];
  const keepalive: boolean[] = [];
  const t = { jetzt: 1_000_000, fehlschlagen: 0 };
  const f = new HoerFortschritt(
    async (s, o) => {
      if (t.fehlschlagen > 0) {
        t.fehlschlagen--;
        throw new Error('Netz weg');
      }
      gespeichert.push(s);
      keepalive.push(o?.keepalive ?? false);
    },
    () => t.jetzt,
    startSek,
  );
  return { f, t, gespeichert, keepalive };
}

/** Spielt `sekunden` Sekunden im Sekundentakt ab, beginnend bei `ab`. */
async function abspielen(a: ReturnType<typeof aufbau>, ab: number, sekunden: number, dauer = 1000) {
  for (let i = 1; i <= sekunden; i++) {
    a.t.jetzt += 1000;
    a.f.position(ab + i, dauer);
    await a.f.abwarten();
  }
}

describe('hoerFortschritt', () => {
  it('konstantenWieApp', () => {
    expect([SPEICHER_ABSTAND_MS, START_SCHUTZ_MS, SCHLUSS_S, PAUSE_PRUEFEN_AB_MS, FREMD_ABWEICHUNG_S]).toEqual([
      15000, 5000, 10, 60000, 5,
    ]);
  });

  it('startVonVornNurWennFertigAmSchluss', () => {
    expect(startSekunden(null, 1000)).toBe(0);
    expect(startSekunden(stand(420), 1000)).toBe(420);
    // Fertig und am Schluss: von vorn.
    expect(startSekunden(stand(995, true), 1000)).toBe(0);
    expect(startSekunden(stand(990, true), 1000)).toBe(0);
    // Fertig markiert, aber noch nicht am Schluss (von Hand markiert): an der Position.
    expect(startSekunden(stand(400, true), 1000)).toBe(400);
    expect(startSekunden(stand(null), 1000)).toBe(0);
  });

  it('fremdNurUeber5s', () => {
    expect(fremdeSekunden(stand(800), 300, 300)).toBe(800);
    expect(fremdeSekunden(stand(294), 400, 300)).toBe(294);
    // Höchstens 5 s Abweichung vom Lokalen oder vom letzten Save: bleiben.
    expect(fremdeSekunden(stand(305), 300, 300)).toBeNull();
    expect(fremdeSekunden(stand(800), 798, 300)).toBeNull();
    expect(fremdeSekunden(stand(800), 300, 797)).toBeNull();
    expect(fremdeSekunden(null, 300, 300)).toBeNull();
    expect(fremdeSekunden(stand(null), 300, 300)).toBeNull();
    // Ohne eigenen Save zählt nur das Lokale.
    expect(fremdeSekunden(stand(800), null, 300)).toBe(800);
  });

  it('fremdFertigZaehltNicht', () => {
    expect(fremdeSekunden(stand(1000, true), 300, 300)).toBeNull();
    expect(fremdeSekunden(stand(500, true), 300, 300)).toBeNull();
  });

  it('nieInSchutzzeit', async () => {
    const a = aufbau();
    await abspielen(a, 100, 4);
    a.f.pause();
    a.f.sprung(104, 100);
    await a.f.beenden();
    expect(a.gespeichert).toEqual([]);
    a.t.jetzt += 1000; // jetzt 5 s nach dem Start
    a.f.position(105, 1000, false);
    a.f.pause();
    await a.f.abwarten();
    expect(a.gespeichert.map((s) => s.sekunden)).toEqual([105]);
  });

  it('alle15sWaehrendWiedergabe', async () => {
    const a = aufbau();
    await abspielen(a, 10, 60);
    expect(a.gespeichert.map((s) => s.sekunden)).toEqual([25, 40, 55, 70]);
    const erster = a.gespeichert[0];
    expect(erster.dauer).toBe(1000);
    expect(erster.anteil).toBeCloseTo(0.025, 9);
    expect(erster.locator).toBeNull();
    expect(erster.fertig).toBeNull();
    // Angehalten (laeuft = false) speichert die Position nicht im Takt.
    a.t.jetzt += 20_000;
    a.f.position(80, 1000, false);
    await a.f.abwarten();
    expect(a.gespeichert).toHaveLength(4);
  });

  it('pauseSpeichertSofort', async () => {
    const a = aufbau();
    await abspielen(a, 0, 20); // speichert bei 15 s
    a.gespeichert.length = 0;
    a.t.jetzt += 300;
    a.f.position(20.3, 1000, false);
    a.f.pause();
    await a.f.abwarten();
    expect(a.gespeichert.map((s) => s.sekunden)).toEqual([20.3]);
    // Pause ohne neue Position speichert nicht doppelt.
    a.f.pause();
    await a.f.abwarten();
    expect(a.gespeichert).toHaveLength(1);
    // Sprung speichert ebenso sofort, Beenden mit keepalive.
    a.f.position(500, 1000, true);
    a.f.sprung(20.3, 500);
    await a.f.abwarten();
    a.f.position(510, 1000, false);
    await a.f.beenden();
    expect(a.gespeichert.map((s) => s.sekunden)).toEqual([20.3, 500, 510]);
    expect(a.keepalive.slice(-3)).toEqual([false, false, true]);
  });

  it('fehlschlagWirdBeimNaechstenAnlassWiederholt', async () => {
    const a = aufbau(40);
    a.t.jetzt += 6000;
    a.t.fehlschlagen = 1;
    a.f.position(50, 1000, false);
    a.f.pause();
    await a.f.abwarten();
    expect(a.gespeichert).toEqual([]);
    expect(a.f.zuletztGespeichertSek).toBe(40);
    a.f.pause();
    await a.f.abwarten();
    expect(a.gespeichert.map((s) => s.sekunden)).toEqual([50]);
    expect(a.f.zuletztGespeichertSek).toBe(50);
    a.f.standUebernommen(800);
    expect(a.f.zuletztGespeichertSek).toBe(800);
  });

  it('endeSetztFertig', async () => {
    const a = aufbau();
    a.t.jetzt += 6000;
    a.f.ende(1000);
    await a.f.abwarten();
    expect(a.gespeichert).toEqual([{ anteil: 1, locator: null, fertig: true, sekunden: 1000, dauer: 1000 }]);
  });

  it('sonstFertigNull', async () => {
    const a = aufbau();
    a.t.jetzt += 6000;
    // Auch kurz vor Schluss nie fertig: das entscheidet ABS selbst (< 10 s Rest).
    a.f.position(999, 1000, false);
    a.f.pause();
    await a.f.abwarten();
    a.f.ende(1000);
    await a.f.abwarten();
    // Wird danach weitergehört (zurückgespult), geht kein fertig mehr mit.
    a.f.position(500, 1000, false);
    a.f.sprung(1000, 500);
    await a.f.abwarten();
    expect(a.gespeichert.map((s) => s.fertig)).toEqual([null, true, null]);
    // Nie false, nie ein Locator.
    for (const s of a.gespeichert) {
      expect(s.fertig).not.toBe(false);
      expect(s.locator).toBeNull();
    }
  });
});
