import { defineConfig } from 'vitest/config';
import { svelte } from '@sveltejs/vite-plugin-svelte';

export default defineConfig(({ mode }) => ({
  plugins: [svelte()],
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
