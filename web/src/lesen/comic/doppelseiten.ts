// Seitengruppen des Comic-Lesers, 1:1 wie Doppelseiten.kt der App.

/** Querformat: Seite 0 (Titel) allein, dann Paare [1,2],[3,4], … ; eine übrige letzte Seite steht allein. */
export function doppelseiten(anzahl: number): number[][] {
  if (anzahl <= 0) return [];
  const gruppen: number[][] = [[0]];
  for (let i = 1; i < anzahl; i += 2) gruppen.push(i + 1 < anzahl ? [i, i + 1] : [i]);
  return gruppen;
}

/** Hochformat: jede Seite allein. */
export function einzelseiten(anzahl: number): number[][] {
  return Array.from({ length: Math.max(anzahl, 0) }, (_, i) => [i]);
}

/** Index der Gruppe, die `seite` enthält; unbekannt → 0. */
export function gruppeVonSeite(gruppen: number[][], seite: number): number {
  return Math.max(
    gruppen.findIndex((g) => g.includes(seite)),
    0,
  );
}

/** Zu speichernde Seite, wenn `gruppe` sichtbar ist: liegt die bisherige Seite darin, bleibt sie (Drehen verschiebt nichts). */
export function neueSeite(gruppen: number[][], gruppe: number, bisher: number): number {
  const g = gruppen[gruppe];
  return g.includes(bisher) ? bisher : g[g.length - 1];
}
