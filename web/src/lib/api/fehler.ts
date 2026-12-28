/** Fehlerarten wie `ApiFehler` in der App (ServerApi.kt). */
export type FehlerArt = 'abgelaufen' | 'nichtErreichbar' | 'server' | 'schonVorhanden';

/** Fehler eines API-Aufrufs; `message` ist der Text für die Oberfläche. */
export class ApiFehler extends Error {
  readonly art: FehlerArt;
  /** Nur bei `schonVorhanden`: das Buch, das schon in der Bibliothek liegt. */
  readonly buchId?: string;

  constructor(art: FehlerArt, meldung: string, buchId?: string) {
    super(meldung);
    this.name = 'ApiFehler';
    this.art = art;
    if (buchId !== undefined) this.buchId = buchId;
  }

  static abgelaufen(): ApiFehler {
    return new ApiFehler('abgelaufen', 'Anmeldung abgelaufen');
  }

  static nichtErreichbar(): ApiFehler {
    return new ApiFehler('nichtErreichbar', 'Server nicht erreichbar');
  }

  static server(meldung: string): ApiFehler {
    return new ApiFehler('server', meldung);
  }

  static schonVorhanden(buchId: string): ApiFehler {
    return new ApiFehler('schonVorhanden', 'Schon in deiner Bibliothek', buchId);
  }
}
