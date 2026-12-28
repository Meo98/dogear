// Listet die Laufzeit-Abhängigkeiten des Webs (ohne devDependencies) als Markdown-Tabelle
// für THIRD_PARTY_NOTICES.md. Die Lizenz kommt aus der package.json jedes Pakets in
// node_modules, nicht aus dem Lock. Nur Node-Bordmittel.
// Aufruf (in web/, nach npm ci):  node scripts/lizenzen.mjs
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const webDir = join(dirname(fileURLToPath(import.meta.url)), '..');

// npm ls meldet bei fehlenden optionalen Paketen einen Fehlercode, liefert das JSON aber trotzdem.
let roh;
try {
  roh = execFileSync('npm', ['ls', '--omit=dev', '--all', '--json'], {
    cwd: webDir,
    encoding: 'utf8',
    maxBuffer: 64 * 1024 * 1024,
  });
} catch (e) {
  if (!e.stdout) throw e;
  roh = e.stdout;
}
const baum = JSON.parse(roh);

/** Lizenzangabe aus package.json (SPDX-String, altes Objekt- oder Listenformat). */
function lizenz(pkg) {
  const l = pkg.license ?? pkg.licenses;
  if (!l) return 'unbekannt';
  if (typeof l === 'string') return l;
  if (Array.isArray(l)) return l.map((x) => (typeof x === 'string' ? x : x.type)).join(' OR ');
  return l.type ?? 'unbekannt';
}

/** Projektseite: homepage, sonst Repository-URL ohne git+/.git. */
function link(pkg) {
  let url = pkg.homepage ?? (typeof pkg.repository === 'string' ? pkg.repository : pkg.repository?.url) ?? '';
  url = url.replace(/^git\+/, '').replace(/\.git$/, '').replace(/^git:\/\//, 'https://');
  if (/^[\w.-]+\/[\w.-]+$/.test(url)) url = `https://github.com/${url}`;
  return url;
}

// Alle Pakete einsammeln (dedupliziert nach Name@Version); Ort in node_modules über den Pfad im Baum.
const gefunden = new Map();
function besuche(deps, pfad) {
  for (const [name, info] of Object.entries(deps ?? {})) {
    const schluessel = `${name}@${info.version}`;
    const ort = join(pfad, 'node_modules', name);
    if (info.resolved && !gefunden.has(schluessel)) gefunden.set(schluessel, { name, version: info.version, ort });
    besuche(info.dependencies, ort);
  }
}
besuche(baum.dependencies, webDir);

/** package.json lesen: zuerst verschachtelt, sonst flach (npm hebt Pakete nach oben). */
function lies(eintrag) {
  for (const ort of [eintrag.ort, join(webDir, 'node_modules', eintrag.name)]) {
    try {
      const pkg = JSON.parse(readFileSync(join(ort, 'package.json'), 'utf8'));
      if (pkg.version === eintrag.version) return pkg;
    } catch {
      // nicht hier, nächsten Ort versuchen
    }
  }
  return null;
}

const zeilen = [...gefunden.values()]
  .sort((a, b) => a.name.localeCompare(b.name))
  .map((e) => {
    const pkg = lies(e);
    if (!pkg) return `| ${e.name} | ${e.version} | (nicht installiert) | |`;
    return `| ${e.name} | ${e.version} | ${lizenz(pkg)} | ${link(pkg)} |`;
  });

console.log('| Package | Version | License | Link |');
console.log('| --- | --- | --- | --- |');
for (const z of zeilen) console.log(z);
