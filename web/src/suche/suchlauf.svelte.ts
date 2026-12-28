// Verbindet das Suchfeld der oberen Leiste (Rahmen) mit der Suchseite: Enter mit demselben Text
// ändert die URL nicht, soll aber neu suchen (C12). Die Suchseite hängt an `suchlauf.nr`.
export const suchlauf = $state({ nr: 0 });

/** Dieselbe Suche noch einmal laden. */
export function neuSuchen(): void {
  suchlauf.nr++;
}
