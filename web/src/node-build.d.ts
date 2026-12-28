// Knappe Typen für die drei Node-Funktionen, die vite.config.ts beim Bauen braucht (pdfjsDaten), ohne
// @types/node als zusätzliches Paket.
declare module 'node:fs/promises' {
  export function cp(quelle: string, ziel: string, optionen?: { recursive?: boolean }): Promise<void>;
}
declare module 'node:path' {
  export function resolve(...teile: string[]): string;
}
declare module 'node:url' {
  export function fileURLToPath(url: URL | string): string;
}
