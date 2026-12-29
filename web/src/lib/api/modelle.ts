// TypeScript-Fassung der gemeinsamen DTOs aus shared/src/main/kotlin/app/liber/shared/Modelle.kt.
// Namen und Felder 1:1 wie in Kotlin. Long/Int/Double sind hier `number` (Zeiten in ms passen sicher).
// Antworten des Servers enthalten wegen encodeDefaults jedes Feld; nur in Anfrage-DTOs, die das Web
// selbst sendet, sind Felder mit Kotlin-Vorgabe optional. Der Vertragstest (vertrag.test.ts) prüft
// diese Typen gegen die Beispiele, die der Server-Test VertragTest.kt schreibt.

export type BuchFormat = 'EPUB' | 'PDF' | 'CBR' | 'CBZ' | 'HOERBUCH' | 'ANDERES';

export interface BuchKurz {
  id: string;
  titel: string;
  autor: string | null;
  reihe: string | null;
  format: BuchFormat;
  hinzugefuegt: number;
  fortschritt: number | null;
  /** Gesamtdauer eines Hörbuchs in Sekunden; für die Restzeit auf der Kachel. */
  dauerSekunden: number | null;
}

/** Ein Buch im Leseverlauf: wann zuletzt gelesen, wann fertig (nur bei fertigen Büchern). */
export interface VerlaufEintrag {
  buch: BuchKurz;
  zuletzt: number;
  fertigAm: number | null;
}

export interface BuchDetail {
  kurz: BuchKurz;
  beschreibung: string | null;
  seiten: number | null;
  dauerSekunden: number | null;
  dateiGroesse: number | null;
  /** true, wenn eine Anfrage dieses Kontos auf das Buch zeigt («Falsches Buch» möglich). */
  ausAnfrage: boolean;
}

export interface Fortschritt {
  buchId: string;
  anteil: number;
  locator: string | null;
  fertig: boolean;
  aktualisiert: number;
  /** Hörbuch: Abspielposition in Sekunden (ABS `currentTime`); sonst null. */
  sekunden: number | null;
}

export interface FortschrittSetzen {
  anteil: number;
  locator: string | null;
  /** true = fertig; null/weggelassen = nichts dazu sagen. Nie false (ABS setzt sonst zurück). */
  fertig?: true | null;
  /** Hörbuch: Abspielposition in Sekunden; gesetzt = Audio-Fortschritt. */
  sekunden?: number | null;
  /** Hörbuch: Gesamtdauer in Sekunden. */
  dauer?: number | null;
  /** true = «Von vorn beginnen»: einziger Weg, auf dem false an ABS geht. */
  vonVorn?: boolean;
}

export interface AnmeldeAnfrage {
  benutzer: string;
  passwort: string;
}

/** Antwort der Web-Anmeldung (`/api/web/…`): nur der Benutzername, das ABS-Token bleibt im Server. */
export interface WebIch {
  benutzer: string;
}

export interface ComicSeite {
  index: number;
  name: string;
}

export interface ComicInhalt {
  buchId: string;
  seiten: ComicSeite[];
}

/** Kapitel eines Hörbuchs; Zeiten in Sekunden ab Buchanfang. */
export interface Kapitel {
  index: number;
  titel: string;
  start: number;
  ende: number;
}

/** Eine Audiodatei; `index` = Position in der Spurliste (0-basiert), `start` = Offset im Gesamtbuch. */
export interface Spur {
  index: number;
  start: number;
  dauer: number;
  mime: string;
}

export interface HoerbuchInhalt {
  buchId: string;
  dauer: number;
  kapitel: Kapitel[];
  spuren: Spur[];
}

export interface Fehler {
  meldung: string;
  /** Nur bei 409 «Schon in deiner Bibliothek»: das vorhandene Buch. */
  buchId: string | null;
}

// --- Suchen und Anfordern ---

/** Was angefordert wird: E-Book/Comic oder Hörbuch. */
export type Art = 'BUCH' | 'HOERBUCH';

/** Treffer aus den Quellen; `quelleId` = `<provider>:<book_id>`, `coverUrl` serverrelativ. */
export interface Fund {
  quelleId: string;
  titel: string;
  autoren: string[];
  coverUrl: string | null;
  jahr: number | null;
  beschreibung: string | null;
  reihe: string | null;
  reihenNummer: number | null;
}

/** Ein konkretes Angebot (Release) zu einem Fund; `format` klein geschrieben, z. B. "epub". */
export interface Angebot {
  angebotId: string;
  format: string | null;
  groesse: number | null;
  quelle: string;
  art: Art;
  titel: string;
}

export type AnfrageStand = 'WARTET' | 'LAEDT' | 'FERTIG' | 'IN_BIBLIOTHEK' | 'FEHLGESCHLAGEN';

/** Eine Anfrage des Kontos; `fortschritt` 0..1 während des Ladens, `buchId` sobald in ABS. */
export interface Anfrage {
  id: number;
  quelleId: string;
  titel: string;
  autoren: string[];
  art: Art;
  stand: AnfrageStand;
  fortschritt: number | null;
  meldung: string | null;
  buchId: string | null;
  erstellt: number;
  nochmalsMoeglich: boolean;
}

/** Antwort auf «Falsches Buch»: diese Angebotsliste öffnen und eine andere Version wählen. */
export interface FalscheVersion {
  quelleId: string;
  art: Art;
  titel: string;
  autoren: string[];
}

/** Antwort der Suche: zuerst die eigene Bibliothek, dann die Quellen; Hinweis, wenn diese ausfallen. */
export interface Suchergebnis {
  bibliothek: BuchKurz[];
  quellen: Fund[];
  quellenHinweis: string | null;
}

/** Anfordern: ohne `angebotId` wählt der Server; `trotzdem` übergeht «Schon in deiner Bibliothek». */
export interface AnfordernAnfrage {
  quelleId: string;
  art: Art;
  angebotId?: string | null;
  trotzdem?: boolean;
  /** Das Web kann die 409-Warnung behandeln und sendet darum true. */
  warnungOk?: boolean;
}

/** Eine Zeile der Startseite; `genre` ist der Katalog-Schlüssel, null bei «Für dich». */
export interface VorschlagReihe {
  titel: string;
  genre: string | null;
  funde: Fund[];
}

/** Vorschläge der Startseite; `erstellt` in ms, `hinweis` wenn Quellen fehlen oder keine Genres gewählt sind. */
export interface Vorschlaege {
  reihen: VorschlagReihe[];
  erstellt: number;
  hinweis: string | null;
}

/** Ein Genre aus dem Katalog: vom Benutzer `gewaehlt` und/oder im Leseprofil vorhanden (`ausLesen`). */
export interface GenreWahl {
  schluessel: string;
  name: string;
  gewaehlt: boolean;
  ausLesen: boolean;
}

/** Lieblingsgenres setzen (Katalog-Schlüssel in Rangfolge, höchstens 8). */
export interface GenreAuswahl {
  schluessel: string[];
}

// Verwaltung (shared/src/main/kotlin/app/liber/shared/Verwaltung.kt)

/**
 * Was der angemeldete Benutzer in der Verwaltung darf; abgeleitet aus seinen ABS-Rechten bzw. seinem eigenen Konto.
 * `coverImBuchordner`: ABS speichert Cover im Buchordner; dann bietet Liber keine Cover an.
 * `absWebUrl`: Adresse der ABS-Weboberfläche; null = kein Knopf «In Audiobookshelf öffnen».
 * `faehigkeiten`: Werte aus `FAEHIGKEIT`, die der Server zusätzlich kann (nur unter eigenen Konten, sonst leer).
 * Ein älterer Server schickt das Feld nicht; `rechteLaden` setzt dann `[]`.
 */
export interface VerwaltungsRechte {
  admin: boolean;
  aendern: boolean;
  loeschen: boolean;
  hochladen: boolean;
  coverImBuchordner: boolean;
  absWebUrl: string | null;
  faehigkeiten: string[];
}

/** Werte für `VerwaltungsRechte.faehigkeiten` (wie `object Faehigkeit` in Kotlin). */
export const FAEHIGKEIT = {
  /** Passwort ändern, Geräte, überall abmelden. */
  KONTO: 'konto',
  /** Benutzerverwaltung (nur Admins sehen sie). */
  KONTEN: 'konten',
  IGNORIERLISTE: 'ignorierliste',
  /** Libers eigene Metadaten-Anbieter (iTunes-Cover nur als Vorschau). */
  EIGENE_ANBIETER: 'eigene_anbieter',
} as const;

/** Ein Buch in einer Verwaltungsliste. `pfad` ist der ABS-`relPath` im Bibliotheksordner. */
export interface VerwaltungsEintrag {
  buch: BuchKurz;
  pfad: string;
  /** ABS findet die Dateien nicht mehr. */
  fehlt: boolean;
  /** ABS hält den Eintrag für ungültig. */
  ungueltig: boolean;
}

/** Übersicht: fehlende Bücher, Gruppen von Doppelten, Bücher mit Dateinamen als Titel. */
export interface VerwaltungUebersicht {
  fehlend: VerwaltungsEintrag[];
  doppelt: VerwaltungsEintrag[][];
  dateinamenTitel: VerwaltungsEintrag[];
}

/** Warum ein Buch entfernt werden darf. */
export type EntfernGrund = 'FEHLT' | 'DOPPELT';

/** Bearbeitbare Metadaten eines Buchs. `stand` ist ABS-`updatedAt` in ms (gegen gleichzeitiges Ändern). */
export interface MetadatenStand {
  buchId: string;
  titel: string;
  autoren: string[];
  reihe: string | null;
  reihenNummer: string | null;
  beschreibung: string | null;
  stand: number;
}

/** Neue Metadaten; `stand` muss dem gelesenen `MetadatenStand.stand` entsprechen. */
export interface MetadatenAendern {
  titel: string;
  autoren: string[];
  reihe: string | null;
  reihenNummer: string | null;
  beschreibung: string | null;
  stand: number;
}

/** Ein Suchtreffer eines Metadaten-Anbieters; ohne URL, nur ob ein Cover da ist. */
export interface Treffer {
  trefferId: string;
  anbieter: string;
  titel: string;
  untertitel: string | null;
  autoren: string | null;
  jahr: string | null;
  reihe: string | null;
  reihenNummer: string | null;
  beschreibung: string | null;
  hatCover: boolean;
}

/** Felder, die aus einem Treffer übernommen werden können. */
export type TrefferFeld = 'TITEL' | 'AUTOREN' | 'REIHE' | 'BESCHREIBUNG' | 'COVER';

/** Gewählte Felder eines gespeicherten Treffers übernehmen; `stand` wie bei `MetadatenAendern`. */
export interface TrefferUebernehmen {
  trefferId: string;
  felder: TrefferFeld[];
  stand: number;
}

// Eigene Konten (shared/src/main/kotlin/app/liber/shared/Konto.kt)

/** Eigenes Passwort ändern (`PUT /api/konto/passwort`). */
export interface PasswortAendern {
  alt: string;
  neu: string;
}

/** Ein angemeldetes Gerät des eigenen Kontos; `id` sind die ersten 16 Hex-Zeichen des Token-Hashes. */
export interface Geraet {
  id: string;
  name: string;
  erstellt: number;
  zuletztGenutzt: number | null;
  /** Das Gerät dieser Anfrage (hier: dieser Browser). */
  diesesGeraet: boolean;
}

/** Ein eigenes Konto in der Benutzerverwaltung. */
export interface KontoInfo {
  id: string;
  name: string;
  admin: boolean;
  aendern: boolean;
  loeschen: boolean;
  hochladen: boolean;
  aktiv: boolean;
  erstellt: number;
  zuletztGesehen: number | null;
}

/** Neues Konto anlegen (nur Admins). */
export interface KontoAnlegen {
  name: string;
  passwort: string;
  admin: boolean;
  aendern: boolean;
  loeschen: boolean;
  hochladen: boolean;
}

/** Rechte und Aktiv-Schalter eines Kontos ändern (nur Admins). */
export interface KontoAendern {
  admin: boolean;
  aendern: boolean;
  loeschen: boolean;
  hochladen: boolean;
  aktiv: boolean;
}

/** Ein Admin setzt einem Konto ein neues Passwort. */
export interface PasswortSetzen {
  neu: string;
}

/** Ein Eintrag der Ignorierliste; `art` ist die Art der Wurzel (`buecher`, `hoerbuecher`), `grund` `fehlt` oder `doppelt`. */
export interface IgnoriertInfo {
  id: number;
  pfad: string;
  art: string;
  titel: string | null;
  grund: string;
  seit: number;
}

/** Metadaten-Anbieter, die ABS selbst abfragt (wie METADATEN_ANBIETER in Kotlin); die Vorgabe für Bücher zuerst. */
export const METADATEN_ANBIETER = ['openlibrary', 'google', 'audible.de', 'itunes'] as const;

/** Chip-Texte der Anbieter. */
export const ANBIETER_NAME: Record<string, string> = {
  google: 'Google Books',
  openlibrary: 'Open Library',
  'audible.de': 'Audible.de',
  itunes: 'iTunes',
};
