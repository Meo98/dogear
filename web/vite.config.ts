import { defineConfig } from 'vitest/config';
import { svelte } from '@sveltejs/vite-plugin-svelte';
import { cp } from 'node:fs/promises';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { Plugin } from 'vite';

/** Feste Daten von PDF.js (CMaps, Standardschriften, Wasm-Decoder, ICC-Profile) nach dist/pdfjs/ kopieren. */
function pdfjsDaten(): Plugin {
  const ORDNER = ['cmaps', 'standard_fonts', 'wasm', 'iccs'];
  let ausgabe = 'dist';
  return {
    name: 'liber-pdfjs-daten',
    apply: 'build',
    configResolved(c) {
      ausgabe = resolve(c.root, c.build.outDir);
    },
    async closeBundle() {
      const quelle = fileURLToPath(new URL('./node_modules/pdfjs-dist/', import.meta.url));
      for (const o of ORDNER) await cp(`${quelle}${o}`, `${ausgabe}/pdfjs/${o}`, { recursive: true });
    },
  };
}

export default defineConfig(({ mode }) => ({
  plugins: [svelte(), pdfjsDaten()],
  // In Tests die Browser-Fassung von Svelte laden (sonst greift die Server-Fassung ohne mount).
  resolve: mode === 'test' ? { conditions: ['browser'] } : undefined,
  // Ausgeliefert wird nur das Gebaute: keine Sourcemaps (nix/web.nix prüft das).
  build: { sourcemap: false },
  server: {
    // Lokaler Prüfserver (Liber-Server auf 8099).
    proxy: { '/api': 'http://127.0.0.1:8099' },
  },
  test: {
    environment: 'jsdom',
    include: ['src/**/*.test.ts'],
    // Feste Zeitzone, damit Datumstests überall gleich laufen.
    env: { TZ: 'Europe/Zurich' },
  },
}));
