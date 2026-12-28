// Metadaten abgleichen: suchen, einen Treffer wählen, gewählte Felder übernehmen (nie blind den ersten).
// Ein globaler Zustand wie `anforderer`: Detail und Verwaltung öffnen ihn, das Blatt hängt einmal in App.svelte.
// Treffer und ihre Cover-URLs bleiben im Server; das Web kennt nur `trefferId` und die Vorschau-Route.
import { api } from '../lib/api/api';
import { ApiFehler } from '../lib/api/fehler';
import type { BuchKurz, Treffer, TrefferFeld } from '../lib/api/modelle';
import { meldung } from '../lib/ui/Meldung.svelte';
import { pfadVon, route } from '../lib/router';
import { aktionsFehler, rechteLaden } from './rechte.svelte';

export const TREFFER_ABGELAUFEN = 'Treffer abgelaufen – bitte neu suchen';
export const UEBERNOMMEN = 'Metadaten übernommen';

/** Ergebnis der Suche wie `Laden` in der App; null = noch nicht gesucht (z. B. ohne Titel). */
export type Suche = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; treffer: Treffer[] };

/** Rückruf nach dem Übernehmen, mit den übernommenen Feldern (Detail lädt bei COVER das Bild neu). */
export type Fertig = (felder: TrefferFeld[]) => void;

class Abgleich {
  /** Das Buch des offenen Blatts; null = Blatt zu. */
  buch = $state<BuchKurz | null>(null);
  titel = $state('');
  autor = $state('');
  anbieter = $state('openlibrary');
  ergebnis = $state<Suche | null>(null);
  /** Meldung zum Übernehmen (409, 422, 502, abgelaufen …); bleibt stehen, bis neu gesucht oder übernommen wird. */
  fehler = $state<string | null>(null);
  uebernimmt = $state(false);
  /** 409 beim Übernehmen: der `stand` ist überholt; «Neu laden» holt ihn frisch, dann erneut übernehmen. */
  veraltet = $state(false);
  /** «Neu laden» läuft. */
  laedtStand = $state(false);

  /** ABS-`updatedAt` beim Öffnen, gegen gleichzeitiges Ändern. */
  private stand = 0;
  private onFertig: Fertig | null = null;
  private suchAuftrag: AbortController | null = null;
  /** Zählt Öffnen und Schliessen: eine Antwort für ein geschlossenes Blatt zählt nicht. */
  private lauf = 0;

  /** Öffnet das Blatt mit dem Anzeigetitel des Buchs und sucht sofort. */
  oeffnen(buch: BuchKurz, stand: number, onFertig?: Fertig) {
    this.suchAuftrag?.abort();
    this.lauf++;
    this.buch = buch;
    this.stand = stand;
    this.onFertig = onFertig ?? null;
    this.titel = buch.titel;
    this.autor = buch.autor ?? '';
    // Open Library für Bücher und Comics: Google Books liefert ohne API-Schlüssel oft nichts (429).
    this.anbieter = buch.format === 'HOERBUCH' ? 'audible.de' : 'openlibrary';
    this.fehler = null;
    this.uebernimmt = false;
    this.veraltet = false;
    this.laedtStand = false;
    void this.suchen();
  }

  /** Sucht mit Titel, Autor und Anbieter; eine laufende Suche wird abgebrochen. */
  async suchen(): Promise<void> {
    const b = this.buch;
    if (!b) return;
    this.suchAuftrag?.abort();
    this.fehler = null;
    const titel = this.titel.trim();
    if (!titel) {
      this.suchAuftrag = null;
      this.ergebnis = null;
      return;
    }
    const auftrag = new AbortController();
    this.suchAuftrag = auftrag;
    this.ergebnis = { art: 'laedt' };
    let ergebnis: Suche;
    try {
      const treffer = await api.treffer(b.id, this.anbieter, titel, this.autor.trim(), auftrag.signal);
      ergebnis = { art: 'fertig', treffer };
    } catch (e) {
      ergebnis = { art: 'fehler', text: aktionsFehler(e, 'Suche fehlgeschlagen') };
    }
    // Abgebrochen oder überholt: das Ergebnis gehört nicht mehr zum Blatt.
    if (auftrag.signal.aborted || this.suchAuftrag !== auftrag) return;
    this.suchAuftrag = null;
    this.ergebnis = ergebnis;
  }

  anbieterWaehlen(a: string) {
    if (!this.buch || a === this.anbieter) return;
    this.anbieter = a;
    void this.suchen();
  }

  /** Übernimmt die gewählten Felder des Treffers; ohne Felder geschieht nichts. */
  async uebernehmen(trefferId: string, felder: TrefferFeld[]): Promise<void> {
    const b = this.buch;
    if (!b || this.uebernimmt || this.laedtStand || felder.length === 0) return;
    const nr = this.lauf;
    this.uebernimmt = true;
    this.fehler = null;
    try {
      await api.abgleichen(b.id, { trefferId, felder, stand: this.stand });
    } catch (e) {
      if (nr !== this.lauf) return;
      this.uebernimmt = false;
      if (e instanceof ApiFehler && e.status === 404) {
        // Treffer nach 30 min verfallen: gleich neu suchen, die Meldung bleibt stehen.
        void this.suchen();
        this.fehler = TREFFER_ABGELAUFEN;
        return;
      }
      // 409 heisst «inzwischen geändert» oder «Cover liegen in ABS im Buchordner»: frische Rechte blenden
      // das Cover-Häkchen aus, «Neu laden» holt den aktuellen Stand.
      if (e instanceof ApiFehler && e.status === 409) {
        void rechteLaden();
        this.veraltet = true;
      }
      this.fehler = aktionsFehler(e, 'Übernehmen fehlgeschlagen');
      return;
    }
    if (nr !== this.lauf) return;
    const fertig = this.onFertig;
    this.schliessen();
    meldung(UEBERNOMMEN);
    fertig?.(felder);
  }

  /** Nach einem 409: den aktuellen `stand` holen; Suche und Treffer bleiben, danach erneut übernehmen. */
  async neuLaden(): Promise<void> {
    const b = this.buch;
    if (!b || this.laedtStand || this.uebernimmt) return;
    const nr = this.lauf;
    this.laedtStand = true;
    try {
      const m = await api.metadaten(b.id);
      if (nr !== this.lauf) return;
      this.stand = m.stand;
      this.veraltet = false;
      this.fehler = null;
    } catch (e) {
      if (nr !== this.lauf) return;
      this.fehler = aktionsFehler(e, 'Laden fehlgeschlagen');
    } finally {
      if (nr === this.lauf) this.laedtStand = false;
    }
  }

  /** Schliesst das Blatt und bricht eine laufende Suche ab. */
  schliessen() {
    this.suchAuftrag?.abort();
    this.suchAuftrag = null;
    this.lauf++;
    this.buch = null;
    this.onFertig = null;
    this.ergebnis = null;
    this.fehler = null;
    this.uebernimmt = false;
    this.veraltet = false;
    this.laedtStand = false;
  }
}

export const abgleich = new Abgleich();

/** Ein Start holt gerade den Stand: weitere Klicks (Doppelklick) tun nichts. */
let startet = false;

/**
 * Für Detail und Verwaltung: holt den aktuellen `stand` des Buchs und öffnet dann das Blatt.
 * Ein Fehler (403, Netz) erscheint als Meldung, das Blatt bleibt zu. Wurde die Seite während des
 * Ladens verlassen, öffnet sich nichts (und es kommt keine Meldung über einer fremden Seite).
 */
export async function abgleichStarten(buch: BuchKurz, onFertig?: Fertig): Promise<void> {
  if (startet) return;
  startet = true;
  const seite = pfadVon(route.ziel);
  let stand: number;
  try {
    stand = (await api.metadaten(buch.id)).stand;
  } catch (e) {
    if (pfadVon(route.ziel) === seite) meldung(aktionsFehler(e, 'Laden fehlgeschlagen'));
    return;
  } finally {
    startet = false;
  }
  if (pfadVon(route.ziel) !== seite) return;
  abgleich.oeffnen(buch, stand, onFertig);
}
