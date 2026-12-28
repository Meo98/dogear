// Anzeige-Formate wie in der App (restzeitText, datumText, groesseText).

/** Restzeit eines Hörbuchs: «2:14 h übrig» ab einer Stunde, sonst «14 min übrig». `dauer` in Sekunden, `anteil` 0..1. */
export function restText(dauer: number, anteil: number): string {
  const min = Math.max(0, Math.floor((dauer * (1 - anteil)) / 60));
  return min >= 60 ? `${Math.floor(min / 60)}:${String(min % 60).padStart(2, '0')} h übrig` : `${min} min übrig`;
}

/** «37 %»: abgerundet wie in der App (fertig erst bei 100 %), begrenzt auf 0..100. */
export function prozent(anteil: number): string {
  return `${Math.min(100, Math.max(0, Math.floor(anteil * 100)))} %`;
}

const zwei = (n: number) => String(n).padStart(2, '0');

/** «26.12.2025» in der Ortszeit des Browsers. */
export function datum(ms: number): string {
  const d = new Date(ms);
  return `${zwei(d.getDate())}.${zwei(d.getMonth() + 1)}.${d.getFullYear()}`;
}

/** Dateigrösse knapp: «12.3 MB» bzw. «850 kB» (1 MB = 1 000 000 B). */
export function groesse(bytes: number): string {
  return bytes >= 1_000_000 ? `${(bytes / 1_000_000).toFixed(1)} MB` : `${Math.floor(bytes / 1000)} kB`;
}

/** Dauer eines Hörbuchs wie `dauerText` in der App: «3 h 25 min» bzw. «45 min». `sekunden` ab Buchanfang. */
export function dauer(sekunden: number): string {
  const min = Math.floor(sekunden / 60);
  return min >= 60 ? `${Math.floor(min / 60)} h ${min % 60} min` : `${min} min`;
}
