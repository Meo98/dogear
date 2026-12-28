import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  alsPreferences,
  groesser,
  kleiner,
  ladeEinstellungen,
  speichereEinstellungen,
  type LeseEinstellungen,
} from './leseEinstellungen';

function system(dunkel: boolean) {
  vi.stubGlobal('matchMedia', (q: string) => ({ matches: dunkel && q.includes('dark'), media: q }));
}

const e = (schriftgroesse: number): LeseEinstellungen => ({ schriftgroesse, thema: 'HELL', scroll: false });

beforeEach(() => {
  localStorage.clear();
  system(false);
});
afterEach(() => vi.unstubAllGlobals());

describe('leseEinstellungen', () => {
  it('rundetAufZehntel', () => {
    expect(groesser(groesser(e(1))).schriftgroesse).toBe(1.2);
    expect(kleiner(kleiner(kleiner(e(1)))).schriftgroesse).toBe(0.7);
  });

  it('grenzen', () => {
    expect(groesser(e(3)).schriftgroesse).toBe(3);
    expect(kleiner(e(0.5)).schriftgroesse).toBe(0.5);
    localStorage.setItem('liber.lesen', JSON.stringify({ schriftgroesse: 9, thema: 'LILA' }));
    expect(ladeEinstellungen()).toEqual({ schriftgroesse: 3, thema: 'HELL', scroll: false });
  });

  it('dunkelVorgabeNachSystem', () => {
    system(true);
    expect(ladeEinstellungen().thema).toBe('DUNKEL');
    system(false);
    expect(ladeEinstellungen().thema).toBe('HELL');
  });

  it('speichertInLocalStorage', () => {
    speichereEinstellungen({ schriftgroesse: 1.3, thema: 'SEPIA', scroll: true });
    expect(JSON.parse(localStorage.getItem('liber.lesen')!)).toEqual({ schriftgroesse: 1.3, thema: 'SEPIA', scroll: true });
    system(true);
    expect(ladeEinstellungen()).toEqual({ schriftgroesse: 1.3, thema: 'SEPIA', scroll: true });
  });

  it('preferencesMitReadiumFarben', () => {
    expect(alsPreferences({ schriftgroesse: 1.2, thema: 'HELL', scroll: false })).toEqual({
      fontSize: 1.2, backgroundColor: '#FFFFFF', textColor: '#121212', scroll: false,
    });
    expect(alsPreferences({ schriftgroesse: 1, thema: 'SEPIA', scroll: false })).toMatchObject({
      backgroundColor: '#FAF4E8', textColor: '#121212',
    });
    expect(alsPreferences({ schriftgroesse: 1, thema: 'DUNKEL', scroll: true })).toMatchObject({
      backgroundColor: '#000000', textColor: '#FEFEFE', scroll: true,
    });
  });
});
