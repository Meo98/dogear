// Rechnet zwischen der Buchzeit (Sekunden ab Buchanfang) und der Position in einer Spur um, wie
// Zeitachse.kt der App. Eine Spurgrenze gehört zur folgenden Spur (100 s bei Spuren à 100 s → Spur 1,
// Offset 0); nur das Buchende bleibt in der letzten Spur. Alle Zeiten in Sekunden.
import type { Kapitel, Spur } from '../lib/api/modelle';

/** Gesamtdauer aus den Spuren (Ende der letzten Spur). */
export function dauerVon(spuren: Spur[]): number {
  const letzte = spuren.at(-1);
  return letzte ? letzte.start + letzte.dauer : 0;
}

/** Spur und Offset in der Spur für `gesamt`; ausserhalb des Buchs auf Anfang bzw. Ende begrenzt. */
export function spurBei(spuren: Spur[], gesamt: number): { index: number; offset: number } {
  if (spuren.length === 0) return { index: 0, offset: 0 };
  const s = Math.min(Math.max(gesamt, 0), dauerVon(spuren));
  let index = 0;
  for (let i = 0; i < spuren.length; i++) if (spuren[i].start <= s) index = i;
  const spur = spuren[index];
  return { index, offset: Math.min(Math.max(s - spur.start, 0), spur.dauer) };
}

/** Buchzeit für `offset` Sekunden in Spur `index`; unbekannte Spur → 0. */
export function gesamtVon(spuren: Spur[], index: number, offset: number): number {
  const spur = spuren[index];
  return spur ? spur.start + offset : 0;
}

/** Kapitel, in dem `gesamt` liegt; vor dem Anfang das erste, ab dem Ende das letzte; ohne Kapitel null. */
export function kapitelBei(kapitel: Kapitel[], gesamt: number): Kapitel | null {
  if (kapitel.length === 0) return null;
  let treffer = kapitel[0];
  for (const k of kapitel) if (k.start <= gesamt) treffer = k;
  return treffer;
}

/** «3:05» bzw. «1:02:03» wie `zeitText` der App. */
export function zeitText(sekunden: number): string {
  const s = Math.max(0, Math.floor(sekunden));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const r = String(s % 60).padStart(2, '0');
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${r}` : `${m}:${r}`;
}
