// Anfordern eines Funds samt Blatt «Andere Version» und Dialog «Schon in deiner Bibliothek»,
// Abbild von Anforderer.kt der App. Ein globaler Zustand: Suche, Fund-Detail und Buch-Detail teilen ihn,
// Blatt und Dialog hängen einmal in App.svelte.
import { api } from '../lib/api/api';
import { ApiFehler } from '../lib/api/fehler';
import type { Angebot, Art, Fund } from '../lib/api/modelle';
import { meldung } from '../lib/ui/Meldung.svelte';

export const ANGEFORDERT_MELDUNG = 'Angefordert – du findest es unter Meine Anfragen';

/** Ladezustand wie `Laden` in der App. */
export type Laden<T> = { art: 'laedt' } | { art: 'fehler'; text: string } | { art: 'fertig'; wert: T };

/** Offenes «Andere Version»-Blatt: Fund, gewählte Art und die geladenen Angebote. */
export interface Blatt {
  fund: Fund;
  art: Art;
  angebote: Laden<Angebot[]>;
}

/** Dialog «Schon in deiner Bibliothek»: das vorhandene Buch und die zurückgestellte Anforderung. */
export interface SchonVorhanden {
  buchId: string;
  fund: Fund;
  art: Art;
  angebotId?: string | null;
}

/** Schlüssel einer Anforderung: `quelleId|ART`. */
export const anforderSchluessel = (fund: Fund, art: Art) => `${fund.quelleId}|${art}`;

const fehlerText = (e: unknown, sonst: string) => (e instanceof Error && e.message ? e.message : sonst);

class Anforderer {
  /** Schlüssel der gerade laufenden Anforderungen; sperrt Doppelklicks. */
  anfordernd = $state<ReadonlySet<string>>(new Set());
  /** Schlüssel der in dieser Sitzung erfolgreich angeforderten Funde. */
  angefordert = $state<ReadonlySet<string>>(new Set());
  blatt = $state<Blatt | null>(null);
  schonVorhanden = $state<SchonVorhanden | null>(null);

  private blattAuftrag: AbortController | null = null;

  /** Fordert an; immer mit `warnungOk`, weil das Web den 409-Dialog kennt. */
  async anfordern(fund: Fund, art: Art, angebotId: string | null = null, trotzdem = false): Promise<void> {
    const schluessel = anforderSchluessel(fund, art);
    if (this.anfordernd.has(schluessel)) return;
    this.anfordernd = new Set([...this.anfordernd, schluessel]);
    try {
      await api.anfordern({ quelleId: fund.quelleId, art, angebotId, trotzdem, warnungOk: true });
      this.angefordert = new Set([...this.angefordert, schluessel]);
      meldung(ANGEFORDERT_MELDUNG);
    } catch (e) {
      if (e instanceof ApiFehler && e.art === 'schonVorhanden' && e.buchId) {
        this.schonVorhanden = { buchId: e.buchId, fund, art, angebotId };
      } else {
        // z. B. 409 «Keine passende Version gefunden …» oder «Diese Version hast du als falsch markiert».
        meldung(fehlerText(e, 'Anfordern fehlgeschlagen'));
      }
    } finally {
      const rest = new Set(this.anfordernd);
      rest.delete(schluessel);
      this.anfordernd = rest;
    }
  }

  /** «Trotzdem anfordern» im Dialog: schliesst ihn und schickt die Anforderung mit `trotzdem`. */
  trotzdemAnfordern(): Promise<void> {
    const d = this.schonVorhanden;
    if (!d) return Promise.resolve();
    this.schonVorhanden = null;
    return this.anfordern(d.fund, d.art, d.angebotId ?? null, true);
  }

  vorhandenSchliessen() {
    this.schonVorhanden = null;
  }

  blattOeffnen(fund: Fund, art: Art = 'BUCH'): Promise<void> {
    return this.angeboteLaden(fund, art);
  }

  blattArt(art: Art): Promise<void> {
    const b = this.blatt;
    if (!b || b.art === art) return Promise.resolve();
    return this.angeboteLaden(b.fund, art);
  }

  blattNochmals(): Promise<void> {
    const b = this.blatt;
    if (!b) return Promise.resolve();
    return this.angeboteLaden(b.fund, b.art);
  }

  /** Schliesst das Blatt und bricht eine laufende Release-Suche ab. */
  blattSchliessen() {
    this.blattAuftrag?.abort();
    this.blattAuftrag = null;
    this.blatt = null;
  }

  /** Für Tests und Abmelden: alles vergessen. */
  zuruecksetzen() {
    this.blattSchliessen();
    this.anfordernd = new Set();
    this.angefordert = new Set();
    this.schonVorhanden = null;
  }

  private async angeboteLaden(fund: Fund, art: Art): Promise<void> {
    this.blattAuftrag?.abort();
    const auftrag = new AbortController();
    this.blattAuftrag = auftrag;
    this.blatt = { fund, art, angebote: { art: 'laedt' } };
    let angebote: Laden<Angebot[]>;
    try {
      angebote = { art: 'fertig', wert: await api.angebote(fund.quelleId, art, auftrag.signal) };
    } catch (e) {
      angebote = { art: 'fehler', text: fehlerText(e, 'Laden fehlgeschlagen') };
    }
    // Abgebrochen oder inzwischen ein anderer Auftrag: das Ergebnis gehört nicht mehr zum Blatt.
    if (auftrag.signal.aborted || this.blattAuftrag !== auftrag) return;
    this.blattAuftrag = null;
    if (this.blatt) this.blatt = { ...this.blatt, angebote };
  }
}

export const anforderer = new Anforderer();
