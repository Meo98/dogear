import { describe, expect, it, vi } from 'vitest';
import { gehe, pfadVon, route, zielAus, zurueckOder, type Ziel } from './router';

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

  it('verwaltungHinUndZurueck', () => {
    expect(zu('/verwaltung')).toEqual({ seite: 'verwaltung' });
    expect(zu('/verwaltung/')).toEqual({ seite: 'verwaltung' });
    expect(pfadVon({ seite: 'verwaltung' })).toBe('/verwaltung');
    expect(zu('/verwaltung/x')).toEqual({ seite: 'unbekannt' });
  });

  it('kontoHinUndZurueck', () => {
    expect(zu('/konto')).toEqual({ seite: 'konto' });
    expect(zu('/konto/')).toEqual({ seite: 'konto' });
    expect(pfadVon({ seite: 'konto' })).toBe('/konto');
    expect(zu('/konto/x')).toEqual({ seite: 'unbekannt' });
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

  it('zurueckOderOhneAppVerlaufZumZiel', () => {
    // Direkt geöffnete Adresse: der Eintrag stammt nicht von der App (kein Marker).
    history.replaceState(null, '', '/lesen/abc');
    const zurueck = vi.spyOn(history, 'back');
    zurueckOder({ seite: 'buch', id: 'abc' });
    expect(zurueck).not.toHaveBeenCalled();
    expect(location.pathname).toBe('/buch/abc');
    expect(route.ziel).toEqual({ seite: 'buch', id: 'abc' });
    // Ersetzt, nicht angehängt: die Detailseite hat danach selbst keinen App-Vorgänger.
    zurueckOder({ seite: 'start' });
    expect(location.pathname).toBe('/');
    expect(zurueck).not.toHaveBeenCalled();
    zurueck.mockRestore();
  });

  it('zurueckOderMitAppVerlaufZurueck', () => {
    history.replaceState(null, '', '/buch/abc');
    gehe({ seite: 'lesen', id: 'abc' });
    const zurueck = vi.spyOn(history, 'back').mockImplementation(() => {});
    zurueckOder({ seite: 'buch', id: 'abc' });
    expect(zurueck).toHaveBeenCalledTimes(1);
    expect(location.pathname).toBe('/lesen/abc');
    // Ein Ersetzen behält den Marker (z. B. Suche, Anmeldung zurück zur Seite).
    gehe({ seite: 'hoeren', id: 'abc' }, undefined, true);
    zurueckOder({ seite: 'buch', id: 'abc' });
    expect(zurueck).toHaveBeenCalledTimes(2);
    zurueck.mockRestore();
  });

  it('zustandOhneMarker', () => {
    const fund = { quelleId: 'q:1', titel: 'T' };
    gehe({ seite: 'fund' }, fund);
    expect(route.zustand).toEqual(fund);
    // Neu laden: der Zustand kommt aus history.state, ebenfalls ohne Marker.
    window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }));
    expect(route.zustand).toEqual(fund);
  });
});
