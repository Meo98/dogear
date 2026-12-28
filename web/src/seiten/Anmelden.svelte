<script lang="ts">
  // Anmeldung mit ABS-Benutzername und Passwort; der Server liegt am selben Origin.
  import { anmelden } from '../lib/sitzung.svelte';

  let benutzer = $state('');
  let passwort = $state('');
  let fehler = $state<string | null>(null);
  let laeuft = $state(false);

  async function absenden(e: SubmitEvent) {
    e.preventDefault();
    if (laeuft) return;
    laeuft = true;
    fehler = null;
    try {
      await anmelden(benutzer.trim(), passwort);
    } catch (err) {
      fehler = err instanceof Error ? err.message : 'Anmelden fehlgeschlagen';
    } finally {
      laeuft = false;
    }
  }
</script>

<main class="anmelden">
  <form onsubmit={absenden}>
    <h1>Liber</h1>
    <label>
      <span>Benutzername</span>
      <input bind:value={benutzer} autocomplete="username" autocapitalize="none" required />
    </label>
    <label>
      <span>Passwort</span>
      <input type="password" bind:value={passwort} autocomplete="current-password" required />
    </label>
    {#if fehler}
      <p class="fehler" role="alert">{fehler}</p>
    {/if}
    <button type="submit" disabled={laeuft}>Anmelden</button>
  </form>
</main>

<style>
  .anmelden {
    display: grid;
    place-items: center;
    min-height: 100dvh;
    padding: 1rem;
  }
  form {
    display: flex;
    flex-direction: column;
    gap: 1rem;
    width: min(100%, 22rem);
  }
  h1 {
    margin: 0 0 0.5rem;
    color: var(--primary);
    font-size: 2rem;
    font-weight: 600;
    text-align: center;
  }
  label {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    font-size: 0.875rem;
  }
  input {
    height: 3.5rem;
    padding: 0 1rem;
    border: 1px solid var(--outline);
    border-radius: 0.25rem;
    background: var(--surface);
    color: var(--on-surface);
    font: inherit;
    font-size: 1rem;
  }
  input:focus-visible {
    outline: 2px solid var(--primary);
    border-color: transparent;
  }
  .fehler {
    margin: 0;
    color: var(--error, #c62828);
  }
  button {
    height: 2.5rem;
    border: none;
    border-radius: 1.25rem;
    background: var(--primary);
    color: var(--on-primary);
    font: inherit;
    font-weight: 500;
    cursor: pointer;
  }
  button:disabled {
    opacity: 0.6;
  }
  button:focus-visible {
    outline: 2px solid var(--primary);
    outline-offset: 2px;
  }
</style>
