// Vertrag mit dem Server: Die Beispiele in web/test/vertrag/ schreibt der Server-Test VertragTest.kt
// mit LiberJson. Hier muss jede Datei genau zu ihrem Typ in modelle.ts passen – fehlende Pflichtfelder,
// falsche Arten und unbekannte Felder (neues Server-Feld, das modelle.ts noch nicht kennt) schlagen fehl.
import { describe, expect, it } from 'vitest';
import type * as M from './modelle';

/** Prüft einen Wert und liefert die Fehlerstellen (leer = passt). */
type Waechter = (wert: unknown, pfad: string) => string[];

const zeichen: Waechter = (w, p) => (typeof w === 'string' ? [] : [`${p}: Text erwartet`]);
const zahl: Waechter = (w, p) => (typeof w === 'number' && Number.isFinite(w) ? [] : [`${p}: Zahl erwartet`]);
const ganz: Waechter = (w, p) => (Number.isInteger(w) ? [] : [`${p}: ganze Zahl erwartet`]);
const wahr: Waechter = (w, p) => (typeof w === 'boolean' ? [] : [`${p}: true/false erwartet`]);
const oderNull =
  (g: Waechter): Waechter =>
  (w, p) =>
    w === null ? [] : g(w, p);
const liste =
  (g: Waechter): Waechter =>
  (w, p) =>
    Array.isArray(w) ? w.flatMap((x, i) => g(x, `${p}[${i}]`)) : [`${p}: Liste erwartet`];
const eins =
  <T extends string>(werte: readonly T[]): Waechter =>
  (w, p) =>
    werte.includes(w as T) ? [] : [`${p}: einer von ${werte.join('|')} erwartet`];

/**
 * Objekt-Wächter: `felder` muss genau die Schlüssel von T nennen (prüft der Typ-Checker), und
 * zur Laufzeit muss das JSON genau diese Schlüssel haben. Der Server schreibt mit encodeDefaults,
 * darum ist jedes Feld vorhanden – auch die in TS optionalen Felder von Anfrage-DTOs.
 */
function objekt<T>(felder: { [K in keyof Required<T>]: Waechter }): Waechter {
  return (w, p) => {
    if (typeof w !== 'object' || w === null || Array.isArray(w)) return [`${p}: Objekt erwartet`];
    const o = w as Record<string, unknown>;
    const fehler: string[] = [];
    for (const [k, g] of Object.entries(felder) as [string, Waechter][]) {
      if (!(k in o)) fehler.push(`${p}.${k}: fehlt`);
      else fehler.push(...g(o[k], `${p}.${k}`));
    }
    for (const k of Object.keys(o)) if (!(k in felder)) fehler.push(`${p}.${k}: in modelle.ts unbekannt`);
    return fehler;
  };
}

const buchFormat = eins<M.BuchFormat>(['EPUB', 'PDF', 'CBR', 'CBZ', 'HOERBUCH', 'ANDERES']);
const art = eins<M.Art>(['BUCH', 'HOERBUCH']);
const anfrageStand = eins<M.AnfrageStand>(['WARTET', 'LAEDT', 'FERTIG', 'IN_BIBLIOTHEK', 'FEHLGESCHLAGEN']);
const trefferFeld = eins<M.TrefferFeld>(['TITEL', 'AUTOREN', 'REIHE', 'BESCHREIBUNG', 'COVER']);

const BuchKurz = objekt<M.BuchKurz>({
  id: zeichen,
  titel: zeichen,
  autor: oderNull(zeichen),
  reihe: oderNull(zeichen),
  format: buchFormat,
  hinzugefuegt: ganz,
  fortschritt: oderNull(zahl),
  dauerSekunden: oderNull(zahl),
});
const Fund = objekt<M.Fund>({
  quelleId: zeichen,
  titel: zeichen,
  autoren: liste(zeichen),
  coverUrl: oderNull(zeichen),
  jahr: oderNull(ganz),
  beschreibung: oderNull(zeichen),
  reihe: oderNull(zeichen),
  reihenNummer: oderNull(zahl),
});
const VerwaltungsEintrag = objekt<M.VerwaltungsEintrag>({
  buch: BuchKurz,
  pfad: zeichen,
  fehlt: wahr,
  ungueltig: wahr,
});

/** Ein Wächter je Vertragsdatei; Schlüssel = Dateiname ohne .json = Typname. */
const waechter: Record<string, Waechter> = {
  BuchKurz,
  VerlaufEintrag: objekt<M.VerlaufEintrag>({ buch: BuchKurz, zuletzt: ganz, fertigAm: oderNull(ganz) }),
  BuchDetail: objekt<M.BuchDetail>({
    kurz: BuchKurz,
    beschreibung: oderNull(zeichen),
    seiten: oderNull(ganz),
    dauerSekunden: oderNull(zahl),
    dateiGroesse: oderNull(ganz),
    ausAnfrage: wahr,
  }),
  Fortschritt: objekt<M.Fortschritt>({
    buchId: zeichen,
    anteil: zahl,
    locator: oderNull(zeichen),
    fertig: wahr,
    aktualisiert: ganz,
    sekunden: oderNull(zahl),
  }),
  FortschrittSetzen: objekt<M.FortschrittSetzen>({
    anteil: zahl,
    locator: oderNull(zeichen),
    fertig: oderNull(wahr),
    sekunden: oderNull(zahl),
    dauer: oderNull(zahl),
    vonVorn: wahr,
  }),
  AnmeldeAnfrage: objekt<M.AnmeldeAnfrage>({ benutzer: zeichen, passwort: zeichen }),
  WebIch: objekt<M.WebIch>({ benutzer: zeichen }),
  ComicInhalt: objekt<M.ComicInhalt>({
    buchId: zeichen,
    seiten: liste(objekt<M.ComicSeite>({ index: ganz, name: zeichen })),
  }),
  HoerbuchInhalt: objekt<M.HoerbuchInhalt>({
    buchId: zeichen,
    dauer: zahl,
    kapitel: liste(objekt<M.Kapitel>({ index: ganz, titel: zeichen, start: zahl, ende: zahl })),
    spuren: liste(objekt<M.Spur>({ index: ganz, start: zahl, dauer: zahl, mime: zeichen })),
  }),
  Fehler: objekt<M.Fehler>({ meldung: zeichen, buchId: oderNull(zeichen) }),
  Fund,
  Angebot: objekt<M.Angebot>({
    angebotId: zeichen,
    format: oderNull(zeichen),
    groesse: oderNull(ganz),
    quelle: zeichen,
    art,
    titel: zeichen,
  }),
  Anfrage: objekt<M.Anfrage>({
    id: ganz,
    quelleId: zeichen,
    titel: zeichen,
    autoren: liste(zeichen),
    art,
    stand: anfrageStand,
    fortschritt: oderNull(zahl),
    meldung: oderNull(zeichen),
    buchId: oderNull(zeichen),
    erstellt: ganz,
    nochmalsMoeglich: wahr,
  }),
  FalscheVersion: objekt<M.FalscheVersion>({ quelleId: zeichen, art, titel: zeichen, autoren: liste(zeichen) }),
  Suchergebnis: objekt<M.Suchergebnis>({
    bibliothek: liste(BuchKurz),
    quellen: liste(Fund),
    quellenHinweis: oderNull(zeichen),
  }),
  AnfordernAnfrage: objekt<M.AnfordernAnfrage>({
    quelleId: zeichen,
    art,
    angebotId: oderNull(zeichen),
    trotzdem: wahr,
    warnungOk: wahr,
  }),
  Vorschlaege: objekt<M.Vorschlaege>({
    reihen: liste(objekt<M.VorschlagReihe>({ titel: zeichen, genre: oderNull(zeichen), funde: liste(Fund) })),
    erstellt: ganz,
    hinweis: oderNull(zeichen),
  }),
  GenreWahl: objekt<M.GenreWahl>({ schluessel: zeichen, name: zeichen, gewaehlt: wahr, ausLesen: wahr }),
  GenreAuswahl: objekt<M.GenreAuswahl>({ schluessel: liste(zeichen) }),
  VerwaltungsRechte: objekt<M.VerwaltungsRechte>({
    admin: wahr,
    aendern: wahr,
    loeschen: wahr,
    hochladen: wahr,
    coverImBuchordner: wahr,
    absWebUrl: oderNull(zeichen),
    faehigkeiten: liste(zeichen),
  }),
  VerwaltungUebersicht: objekt<M.VerwaltungUebersicht>({
    fehlend: liste(VerwaltungsEintrag),
    doppelt: liste(liste(VerwaltungsEintrag)),
    dateinamenTitel: liste(VerwaltungsEintrag),
  }),
  MetadatenStand: objekt<M.MetadatenStand>({
    buchId: zeichen,
    titel: zeichen,
    autoren: liste(zeichen),
    reihe: oderNull(zeichen),
    reihenNummer: oderNull(zeichen),
    beschreibung: oderNull(zeichen),
    stand: ganz,
  }),
  MetadatenAendern: objekt<M.MetadatenAendern>({
    titel: zeichen,
    autoren: liste(zeichen),
    reihe: oderNull(zeichen),
    reihenNummer: oderNull(zeichen),
    beschreibung: oderNull(zeichen),
    stand: ganz,
  }),
  Treffer: objekt<M.Treffer>({
    trefferId: zeichen,
    anbieter: zeichen,
    titel: zeichen,
    untertitel: oderNull(zeichen),
    autoren: oderNull(zeichen),
    jahr: oderNull(zeichen),
    reihe: oderNull(zeichen),
    reihenNummer: oderNull(zeichen),
    beschreibung: oderNull(zeichen),
    hatCover: wahr,
  }),
  TrefferUebernehmen: objekt<M.TrefferUebernehmen>({ trefferId: zeichen, felder: liste(trefferFeld), stand: ganz }),
  // Eigene Konten (shared/src/main/kotlin/app/liber/shared/Konto.kt)
  PasswortAendern: objekt<M.PasswortAendern>({ alt: zeichen, neu: zeichen }),
  Geraet: objekt<M.Geraet>({
    id: zeichen,
    name: zeichen,
    erstellt: ganz,
    zuletztGenutzt: oderNull(ganz),
    diesesGeraet: wahr,
  }),
  KontoInfo: objekt<M.KontoInfo>({
    id: zeichen,
    name: zeichen,
    admin: wahr,
    aendern: wahr,
    loeschen: wahr,
    hochladen: wahr,
    aktiv: wahr,
    erstellt: ganz,
    zuletztGesehen: oderNull(ganz),
  }),
  KontoAnlegen: objekt<M.KontoAnlegen>({
    name: zeichen,
    passwort: zeichen,
    admin: wahr,
    aendern: wahr,
    loeschen: wahr,
    hochladen: wahr,
  }),
  KontoAendern: objekt<M.KontoAendern>({ admin: wahr, aendern: wahr, loeschen: wahr, hochladen: wahr, aktiv: wahr }),
  PasswortSetzen: objekt<M.PasswortSetzen>({ neu: zeichen }),
  IgnoriertInfo: objekt<M.IgnoriertInfo>({
    id: ganz,
    pfad: zeichen,
    art: zeichen,
    titel: oderNull(zeichen),
    grund: zeichen,
    seit: ganz,
  }),
};

const dateien = import.meta.glob<unknown>('../../../test/vertrag/*.json', { eager: true, import: 'default' });
const vertrag = new Map(Object.entries(dateien).map(([pfad, inhalt]) => [pfad.split('/').pop()!.replace(/\.json$/, ''), inhalt]));

describe('vertrag', () => {
  it('jedeDateiHatEinenTyp', () => {
    expect([...vertrag.keys()].sort()).toEqual(Object.keys(waechter).sort());
  });

  for (const [name, g] of Object.entries(waechter)) {
    it(`${name}PasstZumTyp`, () => {
      expect(vertrag.has(name), `${name}.json fehlt`).toBe(true);
      expect(g(vertrag.get(name), name)).toEqual([]);
    });
  }

  it('waechterErkennenAbweichungen', () => {
    // Prüfung muss rot werden können: fehlendes, falsches und unbekanntes Feld.
    expect(waechter.WebIch({}, 'WebIch')).toEqual(['WebIch.benutzer: fehlt']);
    expect(waechter.WebIch({ benutzer: 1 }, 'WebIch')).toEqual(['WebIch.benutzer: Text erwartet']);
    expect(waechter.WebIch({ benutzer: 'a', neu: true }, 'WebIch')).toEqual(['WebIch.neu: in modelle.ts unbekannt']);
  });
});
