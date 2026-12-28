// Media Session API: Medientasten der Tastatur, Sperrbildschirm, GNOME/niri (MPRIS über den Browser).
// Positionen sind Buchzeit (über alle Spuren), nie die Zeit der einzelnen Spur.

/** Was die Systemsteuerung auslösen kann. */
export interface Steuerung {
  abspielen(): void;
  pause(): void;
  /** Springt auf `gesamt` (Buchzeit in Sekunden). */
  suchen(gesamt: number): void;
  vorigesKapitel(): void;
  naechstesKapitel(): void;
  /** Aktuelle Buchzeit. */
  readonly sekunden: number;
}

const SPRUNG_S = 30;

function sitzung(): MediaSession | null {
  return typeof navigator !== 'undefined' && 'mediaSession' in navigator ? navigator.mediaSession : null;
}

/** Ein Handler; nicht unterstützte Aktionen werfen in manchen Browsern, das ist kein Fehler. */
function handler(ms: MediaSession, aktion: MediaSessionAction, h: MediaSessionActionHandler | null) {
  try {
    ms.setActionHandler(aktion, h);
  } catch {
    // vom Browser nicht unterstützt
  }
}

/** Setzt Metadaten (Titel, Autor, Cover) und alle Handler für ein neu geladenes Buch. */
export function einrichten(s: Steuerung, m: { titel: string; autor: string | null; cover: string }): void {
  const ms = sitzung();
  if (!ms) return;
  if (typeof MediaMetadata !== 'undefined') {
    ms.metadata = new MediaMetadata({
      title: m.titel,
      artist: m.autor ?? '',
      album: m.titel,
      artwork: [{ src: m.cover }],
    });
  }
  handler(ms, 'play', () => s.abspielen());
  handler(ms, 'pause', () => s.pause());
  handler(ms, 'stop', () => s.pause());
  handler(ms, 'seekbackward', (d) => s.suchen(s.sekunden - (d.seekOffset ?? SPRUNG_S)));
  handler(ms, 'seekforward', (d) => s.suchen(s.sekunden + (d.seekOffset ?? SPRUNG_S)));
  handler(ms, 'seekto', (d) => {
    if (d.seekTime != null) s.suchen(d.seekTime);
  });
  handler(ms, 'previoustrack', () => s.vorigesKapitel());
  handler(ms, 'nexttrack', () => s.naechstesKapitel());
}

/** Läuft oder ist pausiert. */
export function zustand(laeuft: boolean): void {
  const ms = sitzung();
  if (ms) ms.playbackState = laeuft ? 'playing' : 'paused';
}

/** Position über das ganze Buch; ohne bekannte Dauer nichts. */
export function position(dauer: number, sekunden: number, tempo: number): void {
  const ms = sitzung();
  if (!ms?.setPositionState || !(dauer > 0)) return;
  try {
    ms.setPositionState({ duration: dauer, position: Math.min(Math.max(sekunden, 0), dauer), playbackRate: tempo });
  } catch {
    // ungültige Werte: nichts anzeigen statt abstürzen
  }
}

/** Nichts mehr geladen: Metadaten, Position und Handler weg. */
export function leeren(): void {
  const ms = sitzung();
  if (!ms) return;
  ms.metadata = null;
  ms.playbackState = 'none';
  try {
    ms.setPositionState?.();
  } catch {
    // nichts zu tun
  }
  for (const a of ['play', 'pause', 'stop', 'seekbackward', 'seekforward', 'seekto', 'previoustrack', 'nexttrack'] as const) {
    handler(ms, a, null);
  }
}
