# Teil 8 – KI-Vorlesen: Recherche und Hörtest (2026-12-28)

**Entscheid des Betreibers:** Teil 8 vorerst zurückgestellt. Im Blindtest war Qwen3-TTS 12Hz 1.7B (VoiceDesign-Erzähler, faster-qwen3-tts) am angenehmsten; drei selbst entworfene Stimmen mit Opus-Regie (Aussprache-Lexikon, Pausen, Anweisungen je Absatz, Whisper-Nachprüfung) klangen schlechter. Bei einzelnen Wörtern hört man weiterhin, dass es keine echte Person ist.

## Messwerte Hörtest (Kafka «Die Verwandlung», 288 Wörter, RTX 4080 Laptop 12 GB)

| | Qwen3-TTS 12Hz 1.7B | ZONOS3-Mini | CosyVoice3 + Thorsten |
|---|---|---|---|
| Laufzeit | faster-qwen3-tts 0.5.4, torch 2.16 cu132, transformers 5.15.1 | transformers main (5.28.dev), torch 2.16, fla 0.6.2 | CosyVoice @ace7c47, torch 2.3.1 cu121, Py 3.11 |
| Stimme | VoiceDesign-Erzähler (synthetisch), danach Klon über Base | Preset «Wolfgang» (de, m) | Thorsten (CC0-Datensatz, sft-Sprecher) |
| Sample-Rate | 24 kHz | 44.1 kHz | 24 kHz |
| Ladezeit | 6.5 s (Base) + 8.2 s VoiceDesign einmalig | 4.3 s | 20.6 s |
| Sprechdauer Kafka (netto) | 109.0 s | 130.3 s (langsamstes Tempo) | 100.6 s |
| Rechenzeit Kafka | 41.0 s | 58.7 s | 54.2 s |
| **RTF** | **0.38 (2.7× Echtzeit)** | **0.45 (2.2×)** | **0.54 (1.9×)** |
| **VRAM-Spitze** | **6.1 GB** (Base mit CUDA-Graphs; VoiceDesign-Schritt 4.6 GB) | **3.6 GB** (ohne Codec-Encoder, siehe unten) | **4.1 GB** |
| Whisper-medium-WER Kafka | **3.2 %** (6 S, 3 I) | 4.2 % (8 S, 4 I) | 6.0 % (13 S, 4 I) |
| Echte Aussprachefehler laut Whisper | keine erkennbar | «unruhigem», «Nachheiten» (Narrheiten) | «Sansa» (2×, Samsa), «niederkleiden», «klegelig» (kläglich), «füllen» (fühlen), «Nahheiten» |

## Recherche
Die ausführlichen Berichte (Modelle, Lizenzen, Pipeline EPUB→M4B, Audiobookshelf-Einbindung, GPU-Betrieb) liegen lokal unter `.superpowers/sdd/teil8-recherche-tts.md` und `teil8-recherche-pipeline.md`.

## Für einen späteren Anlauf
- Kandidaten neu prüfen (Modelle entwickeln sich schnell); Qwen3-TTS ist seit März 2026 eingefroren.
- Textnormalisierung: zyphra-textnorm plus eigene Abkürzungstabelle.
- Eigene ABS-Bibliothek «KI-Hörbücher», Erzähler «KI-Stimme», echte Hörbücher haben Vorrang.
