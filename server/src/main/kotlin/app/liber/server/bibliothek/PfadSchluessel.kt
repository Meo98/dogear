package app.liber.server.bibliothek

import java.nio.file.Path
import java.text.Normalizer

/**
 * Normalisierter Vergleichsschlüssel eines absoluten Pfads: `normalize()` (ohne `.`, `..`, doppelte und
 * abschliessende `/`) und Unicode NFC, damit dieselbe Datei auf beiden Seiten gleich heisst. Liegt hier und nicht
 * beim ABS-Backend, weil Übernahme und Schattenbericht ihn brauchen, auch wenn das Backend wegfällt (Fix-Welle M4).
 */
internal fun pfadSchluessel(pfad: Path): String =
    Normalizer.normalize(pfad.toAbsolutePath().normalize().toString(), Normalizer.Form.NFC)
