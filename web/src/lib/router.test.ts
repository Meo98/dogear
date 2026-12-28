import { describe, expect, it } from 'vitest';
import { pfadVon, zielAus, type Ziel } from './router';

const basis = 'http://liber.test';
const zu = (pfad: string): Ziel => zielAus(new URL(pfad, basis));

describe('router', () => {
  it('zielAusPfaden', () => {
    const faelle: [string, Ziel][] = [
      ['/', { seite: 'start' }],
      ['/anmelden', { seite: 'anmelden' }],
      ['/bibliothek', { seite: 'bibliothek' }],
      ['/bibliothek?typ=buecher', { seite: 'bibliothek', typ: 'buecher' }],
      ['/bibliothek?typ=hoerbuecher', { seite: 'bibliothek', typ: 'hoerbuecher' }],
      ['/suche', { seite: 'suche' }],
      ['/suche?q=Kafka', { seite: 'suche', q: 'Kafka' }],
      ['/verlauf', { seite: 'verlauf' }],
      ['/verlauf/anfragen', { seite: 'verlauf', reiter: 'anfragen' }],
      ['/genres', { seite: 'genres' }],
      ['/buch/li_abc-123', { seite: 'buch', id: 'li_abc-123' }],
      ['/fund', { seite: 'fund' }],
      ['/lesen/abc', { seite: 'lesen', id: 'abc' }],
      ['/hoeren/abc', { seite: 'hoeren', id: 'abc' }],
    ];
    for (const [pfad, ziel] of faelle) {
      expect(zu(pfad), pfad).toEqual(ziel);
      expect(pfadVon(ziel), pfad).toBe(pfad);
    }
    expect(zu('/gibtsnicht')).toEqual({ seite: 'unbekannt' });
    expect(zu('/bibliothek?typ=quatsch')).toEqual({ seite: 'bibliothek' });
  });

  it('ungueltigeBuchIdUnbekannt', () => {
    expect(zu('/buch/../x')).toEqual({ seite: 'unbekannt' });
    expect(zu('/buch/a%2Fb')).toEqual({ seite: 'unbekannt' });
    expect(zu('/buch/')).toEqual({ seite: 'unbekannt' });
    expect(zu('/lesen/a b')).toEqual({ seite: 'unbekannt' });
    expect(zu('/hoeren/a/b')).toEqual({ seite: 'unbekannt' });
  });

  it('suchtextKodiert', () => {
    const ziel: Ziel = { seite: 'suche', q: 'Kafka & Co' };
    const pfad = pfadVon(ziel);
    expect(pfad).not.toContain(' ');
    expect(pfad).not.toContain('& ');
    expect(zu(pfad)).toEqual(ziel);
  });
});
