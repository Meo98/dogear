// Dieselben Fälle wie DoppelseitenTest.kt der App.
import { describe, expect, it } from 'vitest';
import { doppelseiten, einzelseiten, gruppeVonSeite, neueSeite } from './doppelseiten';

describe('doppelseiten', () => {
  it('leer', () => expect(doppelseiten(0)).toEqual([]));
  it('einzigeSeite', () => expect(doppelseiten(1)).toEqual([[0]]));
  it('zweiSeiten', () => expect(doppelseiten(2)).toEqual([[0], [1]]));
  it('ungeradeAnzahl', () => expect(doppelseiten(5)).toEqual([[0], [1, 2], [3, 4]]));
  it('geradeAnzahlLasstLetzteAllein', () => expect(doppelseiten(6)).toEqual([[0], [1, 2], [3, 4], [5]]));
  it('einzelseiten', () => expect(einzelseiten(3)).toEqual([[0], [1], [2]]));
});

describe('Seitenabbildung', () => {
  const hoch = einzelseiten(50);
  const quer = doppelseiten(50);

  it('gruppeVonSeiteFindetDieGruppeDerSeite', () => {
    expect(gruppeVonSeite(hoch, 20)).toBe(20);
    expect(gruppeVonSeite(quer, 20)).toBe(10); // [19,20]
    expect(gruppeVonSeite(quer, 0)).toBe(0);
    expect(gruppeVonSeite(quer, 999)).toBe(0); // unbekannt → Anfang
  });

  it('neueSeiteBleibtInnerhalbDerGruppe', () => {
    expect(neueSeite(quer, 10, 19)).toBe(19); // liegt schon drin → unverändert
    expect(neueSeite(quer, 10, 20)).toBe(20);
    expect(neueSeite(quer, 11, 20)).toBe(22); // weitergeblättert → letzte der Gruppe [21,22]
  });

  it('drehenBewegtDiePositionNicht', () => {
    let seite = 3;
    for (let i = 0; i < 4; i++) {
      seite = neueSeite(quer, gruppeVonSeite(quer, seite), seite); // hoch → quer
      seite = neueSeite(hoch, gruppeVonSeite(hoch, seite), seite); // quer → hoch
    }
    expect(seite).toBe(3);
  });
});
