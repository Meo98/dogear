<script lang="ts">
  // Platzhalter, bis die eigentliche Seite gebaut ist.
  import type { Ziel } from '../lib/router';

  let { ziel }: { ziel: Ziel } = $props();

  const TITEL: Record<Ziel['seite'], string> = {
    start: 'Start',
    anmelden: 'Anmelden',
    bibliothek: 'Bibliothek',
    suche: 'Suchen',
    verlauf: 'Verlauf',
    genres: 'Lieblingsgenres',
    buch: 'Buch',
    fund: 'Fund',
    lesen: 'Lesen',
    hoeren: 'Hören',
    verwaltung: 'Verwaltung',
    konto: 'Konto',
    unbekannt: 'Seite nicht gefunden',
  };
</script>

<section class="leer">
  <h1>{TITEL[ziel.seite]}</h1>
</section>
