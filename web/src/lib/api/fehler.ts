/** Fehlerarten wie `ApiFehler` in der App (ServerApi.kt). */
export type FehlerArt = 'abgelaufen' | 'nichtErreichbar' | 'server' | 'schonVorhanden';

/** Fehler eines API-Aufrufs; `message` ist der Text für die Oberfläche. */
export class ApiFehler extends Error {
  readonly art: FehlerArt;
  /** Nur bei `schonVorhanden`: das Buch, das schon in der Bibliothek liegt. */
  readonly buchId?: string;
  /** HTTP-Status einer Fehlerantwort (`server` und `schonVorhanden`), z. B. 403 oder 409 für die Verwaltung. */
  readonly status?: number;
  /** Nur bei 429: Sekunden aus `Retry-After`, bis ein neuer Versuch Sinn hat. */
  readonly retryAfter?: number;

  constructor(art: FehlerArt, meldung: string, buchId?: string, status?: number, retryAfter?: number) {
    super(meldung);
    this.name = 'ApiFehler';
    this.art = art;
    if (buchId !== undefined) this.buchId = buchId;
    if (status !== undefined) this.status = status;
    if (retryAfter !== undefined) this.retryAfter = retryAfter;
  }

  static abgelaufen(): ApiFehler {
    return new ApiFehler('abgelaufen', 'Anmeldung abgelaufen');
  }

  static nichtErreichbar(): ApiFehler {
    return new ApiFehler('nichtErreichbar', 'Server nicht erreichbar');
  }

  static server(meldung: string, status?: number, retryAfter?: number): ApiFehler {
    return new ApiFehler('server', meldung, undefined, status, retryAfter);
  }

  static schonVorhanden(buchId: string): ApiFehler {
    return new ApiFehler('schonVorhanden', 'Schon in deiner Bibliothek', buchId, 409);
  }
}
