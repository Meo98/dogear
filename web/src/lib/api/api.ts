// Dünner Client für die Liber-API, Gegenstück zu ServerApi.kt der App (ohne Ladefunktionen).
// Das Web meldet sich mit dem HttpOnly-Sitzungscookie an (same-origin), nie mit einem Token.
// Jeder Aufruf sendet `X-Liber-Web: 1` (CSRF-Schutz des Servers) und bleibt unter /api/.
import { ApiFehler } from './fehler';
import type {
  Anfrage,
  AnfordernAnfrage,
  EntfernGrund,
  MetadatenAendern,
  MetadatenStand,
  Treffer,
  TrefferUebernehmen,
  VerwaltungsRechte,
  VerwaltungUebersicht,
  Angebot,
  AnmeldeAnfrage,
  Art,
  BuchDetail,
  BuchKurz,
  ComicInhalt,
  FalscheVersion,
  Fehler,
  Geraet,
  IgnoriertInfo,
  KontoAendern,
  KontoAnlegen,
  KontoInfo,
  PasswortAendern,
  PasswortSetzen,
  Fortschritt,
  FortschrittSetzen,
  GenreAuswahl,
  GenreWahl,
  HoerbuchInhalt,
  Suchergebnis,
  VerlaufEintrag,
  Vorschlaege,
  WebIch,
} from './modelle';

/** Zeitlimit für Release-Suchen über Indexer (wie LANGE_SUCHE in der App). */
const LANGE_SUCHE = 150_000;

/** 502, 503, 504: der Liber-Server hinter dem Proxy ist nicht erreichbar. */
const istGatewayFehler = (status: number) => status >= 502 && status <= 504;

const rueckrufe = new Set<() => void>();

/** Rückruf bei jedem 401 einer angemeldeten Anfrage; liefert eine Funktion zum Abmelden des Rückrufs. */
export function onAbgelaufen(cb: () => void): () => void {
  rueckrufe.add(cb);
  return () => rueckrufe.delete(cb);
}

interface Optionen {
  methode?: 'GET' | 'POST' | 'PUT' | 'DELETE';
  body?: unknown;
  /** Langes Zeitlimit für Release-Suchen. */
  lange?: boolean;
  /** Anfrage überlebt das Schliessen der Seite (Fortschritt beim Verlassen). */
  keepalive?: boolean;
  /** Abbruch durch den Aufrufer (z. B. Angebote-Blatt geschlossen). */
  signal?: AbortSignal;
  /** Roher Body (Cover-Upload): geht unverändert mit seinem eigenen Typ, statt `body` als JSON. */
  datei?: Blob;
}

/**
 * Ein Pfadsegment kodieren, damit eine ID nie aus ihrem Segment ausbricht. encodeURIComponent lässt
 * «.» stehen, und der URL-Parser behandelt «.», «..» und auch «%2E»/«%2E%2E» als Punktsegment. Darum
 * wird ein reines Punktsegment doppelt kodiert (%252E): es bleibt ein Segment, der Server sucht nach
 * der ID «%2E%2E», die es nicht gibt, und antwortet 404.
 */
const s = (wert: string | number) => {
  const t = encodeURIComponent(String(wert));
  return t === '.' || t === '..' ? t.replaceAll('.', '%252E') : t;
};

async function aufruf(pfad: string, o: Optionen = {}): Promise<Response> {
  const headers: Record<string, string> = { 'X-Liber-Web': '1', Accept: 'application/json' };
  const init: RequestInit = { method: o.methode ?? 'GET', credentials: 'same-origin', headers };
  if (o.datei !== undefined) {
    headers['Content-Type'] = o.datei.type || 'application/octet-stream';
    init.body = o.datei;
  } else if (o.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(o.body);
  }
  const signale = [o.lange ? AbortSignal.timeout(LANGE_SUCHE) : null, o.signal ?? null].filter((x) => x != null);
  if (signale.length === 1) init.signal = signale[0];
  else if (signale.length > 1) init.signal = AbortSignal.any(signale);
  if (o.keepalive) init.keepalive = true;
  try {
    return await fetch(pfad, init);
  } catch {
    // Netzfehler, Zeitlimit: wie offline behandeln.
    throw ApiFehler.nichtErreichbar();
  }
}

/** Liber-`Fehler` aus einer Fehlerantwort, sonst null (HTML vom Proxy, leer, kaputt). */
async function fehlerAus(antwort: Response): Promise<Fehler | null> {
  try {
    const f: unknown = await antwort.json();
    if (typeof f === 'object' && f !== null && typeof (f as Fehler).meldung === 'string') return f as Fehler;
  } catch {
    // kein JSON
  }
  return null;
}

/**
 * `Retry-After` in Sekunden (der Server schickt Sekunden; ein HTTP-Datum geht auch); null ohne oder bei
 * unlesbarem Header.
 */
function retryAfterAus(antwort: Response): number | null {
  const roh = antwort.headers.get('Retry-After')?.trim();
  if (!roh) return null;
  if (/^\d+$/.test(roh)) return Number(roh);
  const zeit = Date.parse(roh);
  return Number.isNaN(zeit) ? null : Math.max(0, Math.ceil((zeit - Date.now()) / 1000));
}

/** Regeln wie `ServerApi.pruefen`; 401 meldet die abgelaufene Sitzung. */
async function pruefen(antwort: Response): Promise<Response> {
  if (antwort.status === 401) {
    for (const cb of [...rueckrufe]) {
      // Ein kaputter Rückruf darf die anderen (Abmelden, Anmeldung zeigen) nicht verhindern.
      try {
        cb();
      } catch (e) {
        console.error(e);
      }
    }
    throw ApiFehler.abgelaufen();
  }
  if (antwort.ok) return antwort;
  const fehler = await fehlerAus(antwort);
  if (istGatewayFehler(antwort.status) && fehler === null) throw ApiFehler.nichtErreichbar();
  if (antwort.status === 409 && fehler?.buchId) throw ApiFehler.schonVorhanden(fehler.buchId);
  const warten = antwort.status === 429 ? retryAfterAus(antwort) : null;
  throw ApiFehler.server(fehler?.meldung ?? `Fehler ${antwort.status}`, antwort.status, warten ?? undefined);
}

/** Antwort-Body lesen; HTML oder kaputtes JSON wird zu einem Fehler statt zum Absturz. */
async function lesen<T>(antwort: Response): Promise<T> {
  try {
    return (await antwort.json()) as T;
  } catch {
    throw ApiFehler.server('Unerwartete Antwort vom Server');
  }
}

const angemeldet = async (pfad: string, o?: Optionen) => pruefen(await aufruf(pfad, o));
const holen = async <T>(pfad: string, o?: Optionen) => lesen<T>(await angemeldet(pfad, o));

export const api = {
  /** Web-Anmeldung: der Server setzt das Sitzungscookie. 401 heisst hier falsche Zugangsdaten. */
  async anmelden(benutzer: string, passwort: string): Promise<WebIch> {
    const body: AnmeldeAnfrage = { benutzer, passwort };
    const antwort = await aufruf('/api/web/anmelden', { methode: 'POST', body });
    if (antwort.status === 401) {
      throw ApiFehler.server((await fehlerAus(antwort))?.meldung ?? 'Benutzername oder Passwort falsch');
    }
    return lesen<WebIch>(await pruefen(antwort));
  },

  async abmelden(): Promise<void> {
    await angemeldet('/api/web/abmelden', { methode: 'POST' });
  },

  /** Wer ist angemeldet? 401 (`abgelaufen`) = keine gültige Sitzung. */
  ich: () => holen<WebIch>('/api/web/ich'),

  bibliothek: (typ?: string) => holen<BuchKurz[]>('/api/bibliothek' + (typ != null ? `?typ=${s(typ)}` : '')),

  weiter: () => holen<BuchKurz[]>('/api/weiter'),

  buch: (id: string) => holen<BuchDetail>(`/api/buch/${s(id)}`),

  /** Löscht das Buch samt Dateien aus der Bibliothek (der Server prüft das Löschrecht in ABS). */
  async buchLoeschen(id: string): Promise<void> {
    await angemeldet(`/api/buch/${s(id)}`, { methode: 'DELETE' });
  },

  /** «Falsches Buch»: sperrt das Release, löscht das Buch; liefert, wo eine andere Version zu wählen ist. */
  falschesBuch: (id: string) => holen<FalscheVersion>(`/api/buch/${s(id)}/falsch`, { methode: 'POST' }),

  /** Gespeicherter Stand; null, wenn es noch keinen gibt (204). */
  async fortschritt(id: string): Promise<Fortschritt | null> {
    const antwort = await angemeldet(`/api/buch/${s(id)}/fortschritt`);
    return antwort.status === 204 ? null : lesen<Fortschritt>(antwort);
  },

  /** `keepalive` für das Speichern beim Verlassen der Seite. */
  async fortschrittSetzen(id: string, f: FortschrittSetzen, o: { keepalive?: boolean } = {}): Promise<void> {
    await angemeldet(`/api/buch/${s(id)}/fortschritt`, { methode: 'PUT', body: f, keepalive: o.keepalive });
  },

  comicInhalt: (id: string) => holen<ComicInhalt>(`/api/buch/${s(id)}/comic`),

  hoerbuch: (id: string) => holen<HoerbuchInhalt>(`/api/buch/${s(id)}/hoerbuch`),

  /** `signal`: eine überholte Suche abbrechen (neuer Text, Seite verlassen). */
  suche: (text: string, signal?: AbortSignal) => holen<Suchergebnis>(`/api/suche?q=${s(text)}`, { signal }),

  /** Release-Suche über Indexer: dauert teils über eine Minute, daher das lange Zeitlimit. */
  angebote: (quelleId: string, art: Art, signal?: AbortSignal) =>
    holen<Angebot[]>(`/api/quelle/angebote?quelleId=${s(quelleId)}&art=${s(art)}`, { lange: true, signal }),

  /** Ohne `angebotId` sucht der Server die Releases ggf. neu, daher ebenfalls das lange Zeitlimit. */
  anfordern: (a: AnfordernAnfrage) => holen<Anfrage>('/api/anfragen', { methode: 'POST', body: a, lange: true }),

  vorschlaege: () => holen<Vorschlaege>('/api/vorschlaege'),

  verlauf: () => holen<VerlaufEintrag[]>('/api/verlauf'),

  genres: () => holen<GenreWahl[]>('/api/genres'),

  /** Lieblingsgenres ersetzen: Katalog-Schlüssel in Rangfolge, höchstens 8. */
  async genresSetzen(schluessel: string[]): Promise<void> {
    const body: GenreAuswahl = { schluessel };
    await angemeldet('/api/genres', { methode: 'PUT', body });
  },

  anfragen: () => holen<Anfrage[]>('/api/anfragen'),

  nochmals: (id: number) => holen<Anfrage>(`/api/anfragen/${s(id)}/nochmals`, { methode: 'POST' }),

  // Verwaltung (Teil 7): jede Aktion prüft der Server mit den ABS-Rechten des Kontos.

  rechte: () => holen<VerwaltungsRechte>('/api/verwaltung/rechte'),

  uebersicht: () => holen<VerwaltungUebersicht>('/api/verwaltung/uebersicht'),

  /** Stösst den Scan aller Buch-Bibliotheken an (202); ABS scannt im Hintergrund. */
  async scan(): Promise<void> {
    await angemeldet('/api/verwaltung/scan', { methode: 'POST' });
  },

  /** Entfernt nur den Eintrag in ABS, nie Dateien; der Server prüft den Grund vorher frisch (409 sonst). */
  async eintragEntfernen(id: string, grund: EntfernGrund): Promise<void> {
    await angemeldet(`/api/verwaltung/eintrag/${s(id)}?grund=${grund === 'FEHLT' ? 'fehlt' : 'doppelt'}`, {
      methode: 'DELETE',
    });
  },

  metadaten: (id: string) => holen<MetadatenStand>(`/api/verwaltung/buch/${s(id)}/metadaten`),

  metadatenSetzen: (id: string, m: MetadatenAendern) =>
    holen<MetadatenStand>(`/api/verwaltung/buch/${s(id)}/metadaten`, { methode: 'PUT', body: m }),

  /** Rohes Bild als Body (kein Multipart); Grösse und Typ prüft der Server. */
  async coverHochladen(id: string, datei: Blob): Promise<void> {
    await angemeldet(`/api/verwaltung/buch/${s(id)}/cover`, { methode: 'PUT', datei });
  },

  /** Treffer eines Metadaten-Anbieters; `signal` bricht eine überholte Suche ab. */
  treffer: (id: string, anbieter: string, titel: string, autor: string, signal?: AbortSignal) =>
    holen<Treffer[]>(`/api/verwaltung/buch/${s(id)}/treffer?${new URLSearchParams({ anbieter, titel, autor })}`, {
      signal,
    }),

  abgleichen: (id: string, t: TrefferUebernehmen) =>
    holen<MetadatenStand>(`/api/verwaltung/buch/${s(id)}/abgleich`, { methode: 'POST', body: t }),

  /** Ignorierliste (nur unter eigenen Konten). */
  ignoriert: () => holen<IgnoriertInfo[]>('/api/verwaltung/ignoriert'),

  /** Nimmt einen Eintrag der Ignorierliste zurück; der Server stösst danach einen Scan an. */
  async ignoriertZuruecknehmen(id: number): Promise<void> {
    await angemeldet(`/api/verwaltung/ignoriert/${s(id)}`, { methode: 'DELETE' });
  },

  // Benutzerverwaltung (nur Admins, nur unter eigenen Konten); 409 bei letztem Admin oder vergebenem Namen.

  konten: () => holen<KontoInfo[]>('/api/verwaltung/konten'),

  kontoAnlegen: (k: KontoAnlegen) => holen<KontoInfo>('/api/verwaltung/konten', { methode: 'POST', body: k }),

  kontoAendern: (id: string, k: KontoAendern) =>
    holen<KontoInfo>(`/api/verwaltung/konten/${s(id)}`, { methode: 'PUT', body: k }),

  async kontoPasswortSetzen(id: string, neu: string): Promise<void> {
    const body: PasswortSetzen = { neu };
    await angemeldet(`/api/verwaltung/konten/${s(id)}/passwort`, { methode: 'PUT', body });
  },

  async kontoLoeschen(id: string): Promise<void> {
    await angemeldet(`/api/verwaltung/konten/${s(id)}`, { methode: 'DELETE' });
  },

  // Eigenes Konto (nur unter eigenen Konten, Fähigkeit `konto`).

  geraete: () => holen<Geraet[]>('/api/konto/geraete'),

  async geraetAbmelden(id: string): Promise<void> {
    await angemeldet(`/api/konto/geraete/${s(id)}`, { methode: 'DELETE' });
  },

  /** Widerruft alle Tokens des Kontos, auch den dieser Sitzung. */
  async ueberallAbmelden(): Promise<void> {
    await angemeldet('/api/konto/ueberall-abmelden', { methode: 'POST' });
  },

  /** 403 «Altes Passwort falsch», 422 bei einem ungültigen neuen Passwort (Meldung vom Server). */
  async passwortAendern(alt: string, neu: string): Promise<void> {
    const body: PasswortAendern = { alt, neu };
    await angemeldet('/api/konto/passwort', { methode: 'PUT', body });
  },

  // URL-Helfer für <img>, <audio>, PDF.js und Readium; das Cookie reist von selbst mit.
  coverUrl: (id: string) => `/api/buch/${s(id)}/cover`,
  seitenUrl: (id: string, index: number, groesse = 'gross') =>
    `/api/buch/${s(id)}/comic/seite/${s(index)}?groesse=${s(groesse)}`,
  spurUrl: (id: string, index: number) => `/api/buch/${s(id)}/spur/${s(index)}`,
  dateiUrl: (id: string) => `/api/buch/${s(id)}/datei`,
  pubManifestUrl: (id: string) => `/api/buch/${s(id)}/pub/manifest.json`,
  /** Vorschau eines Treffer-Covers; der Server holt es nur von den Anbieter-Hosts. */
  trefferCoverUrl: (trefferId: string) => `/api/verwaltung/treffer/${s(trefferId)}/cover`,
};
