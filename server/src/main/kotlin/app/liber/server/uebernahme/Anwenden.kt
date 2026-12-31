package app.liber.server.uebernahme

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.DateiZeile
import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.Wurzel
import app.liber.server.bibliothek.lesen.Metadaten
import app.liber.server.bibliothek.lesen.kapitelTitel
import app.liber.server.bibliothek.lesen.zusammenfuehren
import app.liber.server.bibliothek.pfadSchluessel
import app.liber.server.bibliothek.scan.Feld
import app.liber.server.bibliothek.umschluesselnMitCover
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.fortschritt.weiterFolge
import app.liber.server.konten.Konto
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.NameVergeben
import app.liber.server.konten.Rechte
import app.liber.server.konten.Uebernommen
import app.liber.server.konten.nameKlein
import app.liber.shared.BuchFormat
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Toleranz für Spurdauer und Kapitelstarts in Sekunden, wie `TOLERANZ_S` im Schattenbericht (eigene Konstante:
 * Der Schattenbericht fällt im Abschalten-Block weg).
 */
internal const val SPUR_TOLERANZ_S = 0.5

/** Namen der Schritte von [anwenden], in dieser Reihenfolge; [anwenden] meldet jeden an `nachSchritt`. */
internal object Schritt {
    const val BENUTZER = "benutzer"
    const val UMSCHLUESSELN = "umschluesseln"
    const val METADATEN = "metadaten"
    const val COVER = "cover"
    const val SPUREN = "spuren"
    const val FORTSCHRITT = "fortschritt"
}

/** Erlaubte Buch-IDs (wie `BuchIdPruefen` und der ABS-ID-Index): ABS vergibt UUIDs. */
private val BUCH_ID = Regex("[A-Za-z0-9_-]{1,64}")

/** Ein bcrypt-Hash, wie ABS ihn in `users.pash` ablegt (`$2a$`, `$2b$` oder `$2y$`, Kosten, 53 Zeichen). */
private val BCRYPT = Regex("""\$2[aby]\$\d{2}\$[./A-Za-z0-9]{53}""")

/** Grund, der bei einem fehlenden oder unbrauchbaren `pash` im Bericht steht (Entscheid 5). */
internal const val PASSWORT_SETZEN = "in ABS zuerst ein Passwort setzen"

/**
 * Bildet die ABS-Kopie [daten] auf die Datenbank [db] ab (Entscheide 5, 7–11), Schritt für Schritt: Benutzer,
 * Umschlüsseln, Metadaten, Cover, Spuren, Fortschritt. Nach jedem Schritt läuft [nachSchritt] mit dem Namen aus
 * [Schritt] (Testhaken). Ein blockierender Befund schreibt den betroffenen Benutzer bzw. das betroffene Buch nicht
 * und steht in der Liste; spätere Schritte übergehen ihn (F10), damit der Bericht immer vollständig ist.
 * Wiederholbar: Ein zweiter Lauf mit derselben Kopie schreibt nichts und meldet nichts (F14).
 *
 * Umschlüsselungen stehen als [Art.UEBERNOMMEN] mit Feld `id` (ABS-ID in `abs`, alte ID in `liber`) in der Liste.
 */
internal fun anwenden(
    daten: AbsKopieDaten,
    db: AnfrageDb,
    wurzeln: List<Wurzel>,
    cover: CoverAblage,
    coverKopie: Path,
    uhr: () -> Long,
    nachSchritt: (String) -> Unit = {},
): List<Abweichung> {
    val lauf = Abbildung(daten, db, wurzeln, cover, coverKopie, uhr)
    lauf.benutzer()
    nachSchritt(Schritt.BENUTZER)
    lauf.umschluesseln()
    nachSchritt(Schritt.UMSCHLUESSELN)
    lauf.metadaten()
    nachSchritt(Schritt.METADATEN)
    lauf.cover()
    nachSchritt(Schritt.COVER)
    lauf.spuren()
    nachSchritt(Schritt.SPUREN)
    lauf.fortschritt()
    nachSchritt(Schritt.FORTSCHRITT)
    return lauf.aus
}

private class Abbildung(
    private val daten: AbsKopieDaten,
    db: AnfrageDb,
    private val wurzeln: List<Wurzel>,
    private val cover: CoverAblage,
    private val coverKopie: Path,
    private val uhr: () -> Long,
) {
    private val bib = BibliothekDb(db)
    private val konten = KontenDb(db, uhr)
    private val fdb = FortschrittDb(db)
    private val orte = Orte(wurzeln)
    val aus = mutableListOf<Abweichung>()

    /** ABS-Benutzer, die nach dem Benutzer-Schritt in Liber stehen. */
    private val benutzerOk = HashSet<String>()

    /** ABS-Bücher, die nach dem Umschlüsseln unter ihrer ABS-ID in Liber stehen. */
    private val buchOk = LinkedHashSet<String>()

    /** ABS-Bücher mit blockierendem Befund; spätere Schritte übergehen sie (F10). */
    private val buchBlockiert = HashSet<String>()

    /** ABS-Bücher, die in ABS fehlen und kein Liber-Gegenstück haben (Hinweis, kein Block); ihr Fortschritt wird gemeldet. */
    private val buchFehlt = HashMap<String, AbsKopieBuch>()

    private fun melden(art: Art, wo: String, feld: String, abs: String?, liber: String?) {
        aus += Abweichung(art, wo, feld, abs, liber)
    }

    // --- Benutzer (Entscheid 5) ---

    private data class Plan(val u: AbsKopieBenutzer, val name: String, val typ: KontoTyp, val rechte: Rechte)

    fun benutzer() {
        val vorhanden = konten.alle()
        val plan = mutableListOf<Plan>()
        for (u in daten.benutzer) {
            val name = anzeigeName(u.name)
            val wo = name.ifEmpty { "(ohne Namen)" }
            if (name.isEmpty()) {
                melden(Art.BLOCKIERT, wo, "name", "leer", null)
                continue
            }
            val (typ, rechte) = when (u.typ) {
                "root", "admin" -> KontoTyp.ADMIN to Rechte.ALLE
                "user" -> KontoTyp.NORMAL to Rechte(admin = false, aendern = u.aendern, loeschen = u.loeschen, hochladen = u.hochladen)
                "guest" -> KontoTyp.NORMAL to Rechte.KEINE
                else -> {
                    melden(Art.BLOCKIERT, wo, "typ", kurz(u.typ), null)
                    continue
                }
            }
            val pash = u.pash
            if (pash.isNullOrEmpty() || !BCRYPT.matches(pash)) {
                // Nur «leer» oder «ungültig», nie der Wert selbst (Review Focus 5).
                melden(Art.BLOCKIERT, wo, "passwort", "${if (pash.isNullOrEmpty()) "leer" else "ungültig"} – $PASSWORT_SETZEN", null)
                continue
            }
            val anderer = vorhanden.firstOrNull { it.id != u.id && nameKlein(it.name) == nameKlein(name) }
            if (anderer != null) {
                melden(Art.BLOCKIERT, wo, "name", name, anderer.name)
                continue
            }
            plan += Plan(u, name, typ, rechte)
        }
        // Danach muss mindestens ein aktiver Admin bestehen; sonst wird kein Konto geschrieben.
        val adminNachher = vorhanden.associate { it.id to (it.typ == KontoTyp.ADMIN && it.aktiv) }.toMutableMap()
        for (k in plan) adminNachher[k.u.id] = k.typ == KontoTyp.ADMIN && k.u.aktiv
        if (adminNachher.values.none { it }) {
            melden(Art.BLOCKIERT, "Konten", "admin", "kein aktives Admin-Konto nach der Übernahme", null)
            return
        }
        for (k in plan) {
            val vorher = konten.nachId(k.u.id)
            val ergebnis = try {
                konten.uebernehmen(k.u.id, k.name, k.u.pash!!, k.typ, k.rechte, k.u.aktiv)
            } catch (e: NameVergeben) {
                // Zwei ABS-Namen, die sich nur in der Gross-/Kleinschreibung unterscheiden.
                melden(Art.BLOCKIERT, k.name, "name", k.name, konten.nachName(k.name)?.first?.name)
                continue
            }
            benutzerOk += k.u.id
            val neu = kontoText(k.name, k.typ, k.rechte, k.u.aktiv)
            when (ergebnis) {
                Uebernommen.NEU -> melden(Art.UEBERNOMMEN, k.name, "konto", "$neu (neu)", null)
                Uebernommen.GEAENDERT -> {
                    val alt = vorher?.let { kontoText(it) }
                    melden(Art.UEBERNOMMEN, k.name, "konto", if (alt == neu) "$neu (Passwort aus ABS)" else neu, alt)
                }
                Uebernommen.GLEICH -> Unit
            }
        }
    }

    // --- Bücher zuordnen und umschlüsseln (Entscheid 7, F8, F13) ---

    fun umschluesseln() {
        val frei = LinkedHashMap<String, BuchZeile>()
        for (z in bib.zeilen()) frei[z.buch.id] = z
        val zuordnung = LinkedHashMap<String, BuchZeile>()
        val offen = mutableListOf<AbsKopieBuch>()
        for (b in daten.buecher) {
            if (!BUCH_ID.matches(b.id)) {
                melden(Art.BLOCKIERT, orte.absWo(b), "id", "ungültige ABS-ID", null)
                buchBlockiert += b.id
                continue
            }
            val gleich = frei.remove(b.id)
            if (gleich != null) zuordnung[b.id] = gleich else offen += b
        }
        // Danach eindeutig über den Pfad, dann über ino, beides nur unter noch nicht zugeordneten Zeilen.
        for (b in offen.toList()) {
            val schluessel = pfadOderNull(b.pfad)?.let(::schluessel).orEmpty()
            if (schluessel.isEmpty()) continue
            val treffer = frei.values.filter { z -> orte.liberPfad(z)?.let { schluessel(it).any(schluessel::contains) } == true }
            if (treffer.size == 1) {
                zuordnung[b.id] = treffer.single()
                frei.remove(treffer.single().buch.id)
                offen.remove(b)
            }
        }
        for (b in offen.toList()) {
            val ino = b.ino ?: continue
            val treffer = frei.values.filter { it.ino == ino }
            if (treffer.size == 1) {
                zuordnung[b.id] = treffer.single()
                frei.remove(treffer.single().buch.id)
                offen.remove(b)
            }
        }
        for (b in offen) {
            buchBlockiert += b.id
            // In ABS als fehlend markiert und in Liber nicht da: nichts zu übernehmen, nur ein Hinweis.
            if (b.fehlt) {
                melden(Art.HINWEIS, orte.absWo(b), "buch", "fehlt in ABS", "nicht in Liber")
                buchFehlt[b.id] = b
            } else {
                melden(Art.BLOCKIERT, orte.absWo(b), "buch", kurz(b.titel ?: "(ohne Titel)"), "kein Gegenstück")
            }
        }
        for ((absId, z) in zuordnung) {
            val alt = z.buch.id
            if (alt == absId) {
                buchOk += absId
                continue
            }
            val wo = orte.liberWo(z)
            val grund = when {
                bib.hatLokalenFortschritt(alt) -> "lokaler Fortschritt an der alten ID"
                !z.absIdOffen -> "die alte ID gilt schon als ABS-ID"
                else -> null
            }
            if (grund == null && umschluesselnMitCover(bib, cover, alt, absId, wo, auchGeprueft = true)) {
                melden(Art.UEBERNOMMEN, wo, "id", absId, alt)
                buchOk += absId
            } else {
                melden(Art.BLOCKIERT, wo, "umschluesseln", "$absId (${grund ?: "abgelehnt"})", alt)
                buchBlockiert += absId
            }
        }
    }

    // --- Metadaten (Entscheid 8, F9, F11) ---

    fun metadaten() {
        for (b in daten.buecher) {
            if (b.id !in buchOk) continue
            // Ein Bereinigungsweg für alle Felder (E8): wie eine Quelle des Scanners durch zusammenfuehren.
            val m = zusammenfuehren(
                listOf(
                    Metadaten(
                        titel = b.titel, untertitel = b.untertitel, autoren = b.autoren, sprecher = b.sprecher,
                        reihen = b.reihen, beschreibungHtml = b.beschreibungHtml, isbn = b.isbn, asin = b.asin,
                        sprache = b.sprache, verlag = b.verlag, jahr = b.jahr, genres = b.genres, tags = b.tags,
                    ),
                ),
            )
            val zeilen = mutableListOf<Abweichung>()
            bib.vonHandAendern(b.id, null, uhr()) { alt ->
                val wo = orte.liberWo(alt)
                var z = alt
                val hand = alt.vonHand.toMutableSet()
                // Nur nicht leere ABS-Felder überschreiben und sperren; leere bleiben beim Scanner.
                fun <T : Any> feld(name: String, neu: T?, altWert: T?, text: (T) -> String, setzen: (BuchZeile, T) -> BuchZeile) {
                    if (neu == null) return
                    hand += name
                    if (neu == altWert) return
                    zeilen += Abweichung(Art.UEBERNOMMEN, wo, name, kurz(text(neu)), altWert?.let { kurz(text(it)) })
                    z = setzen(z, neu)
                }
                val liste = { l: List<String> -> l.joinToString(", ") }
                feld(Feld.TITEL, m.titel, alt.buch.titel, { it }) { s, v -> s.copy(buch = s.buch.copy(titel = v)) }
                feld(Feld.UNTERTITEL, m.untertitel, alt.buch.untertitel, { it }) { s, v -> s.copy(buch = s.buch.copy(untertitel = v)) }
                feld(Feld.AUTOREN, m.autoren.ifEmpty { null }, alt.buch.autoren, liste) { s, v -> s.copy(buch = s.buch.copy(autoren = v)) }
                feld(Feld.SPRECHER, m.sprecher.ifEmpty { null }, alt.buch.sprecher, liste) { s, v -> s.copy(buch = s.buch.copy(sprecher = v)) }
                feld(Feld.REIHEN, m.reihen.ifEmpty { null }, alt.buch.reihen, ::reihenText) { s, v -> s.copy(buch = s.buch.copy(reihen = v)) }
                val beschreibung = m.beschreibungHtml?.let { html -> m.beschreibung?.let { html to it } }
                val altBeschreibung = alt.beschreibungHtml?.let { html -> html to alt.buch.beschreibung.orEmpty() }
                feld(Feld.BESCHREIBUNG, beschreibung, altBeschreibung, { it.second }) { s, v ->
                    s.copy(beschreibungHtml = v.first, buch = s.buch.copy(beschreibung = v.second))
                }
                feld(Feld.ISBN, m.isbn, alt.buch.isbn, { it }) { s, v -> s.copy(buch = s.buch.copy(isbn = v)) }
                feld(Feld.ASIN, m.asin, alt.asin, { it }) { s, v -> s.copy(asin = v) }
                feld(Feld.SPRACHE, m.sprache, alt.sprache, { it }) { s, v -> s.copy(sprache = v) }
                feld(Feld.VERLAG, m.verlag, alt.verlag, { it }) { s, v -> s.copy(verlag = v) }
                feld(Feld.JAHR, m.jahr, alt.jahr, { it }) { s, v -> s.copy(jahr = v) }
                feld(Feld.GENRES, m.genres.ifEmpty { null }, alt.buch.genres, liste) { s, v -> s.copy(buch = s.buch.copy(genres = v)) }
                feld(Feld.TAGS, m.tags.ifEmpty { null }, alt.tags, liste) { s, v -> s.copy(tags = v) }
                // F9: hinzugefuegt = ABS-createdAt, ohne Sperre (der Scanner überschreibt hinzugefuegt nie).
                val hinzugefuegt = b.erstellt.takeIf { it > 0 } ?: alt.buch.hinzugefuegt
                z.copy(buch = z.buch.copy(hinzugefuegt = hinzugefuegt), vonHand = hand)
            }
            aus += zeilen
        }
    }

    // --- Cover (Entscheid 9) ---

    fun cover() {
        for (b in daten.buecher) {
            if (b.id !in buchOk || b.coverDatei == null) continue
            val z = bib.zeile(b.id) ?: continue
            val wo = orte.liberWo(z)
            val liberCover = if (z.cover != null) "ja" else "nein"
            // Der ABS-Pfad selbst steht nie im Bericht (Review Focus 5), nur ob die Datei da ist.
            val bytes = coverLesen(b)
            if (bytes == null) {
                melden(Art.HINWEIS, wo, Feld.COVER, "Datei fehlt in der Kopie", liberCover)
                continue
            }
            val hash = sha256(bytes)
            if (z.coverHash == hash && z.cover?.startsWith("$COVER_QUELLE.") == true && Feld.COVER in z.vonHand) continue
            val info = cover.speichern(b.id, bytes, COVER_QUELLE)
            if (info == null) {
                melden(Art.HINWEIS, wo, Feld.COVER, "kein gültiges Bild", liberCover)
                continue
            }
            bib.vonHandAendern(b.id, null, uhr()) { alt ->
                alt.copy(cover = info.datei, coverHash = info.hash, vonHand = alt.vonHand + Feld.COVER)
            }
            if (z.coverHash != info.hash || z.cover != info.datei) melden(Art.UEBERNOMMEN, wo, Feld.COVER, "aus ABS", z.cover)
        }
    }

    /**
     * Die Cover-Bytes zu [b]: zuerst `<coverKopie>/<itemId>/<dateiname>`, sonst das ABS-`coverPath` selbst, wenn es
     * unter einer Medienwurzel liegt. Nur gewöhnliche Dateien (kein Symlink), höchstens [CoverAblage.MAX_BYTES].
     */
    private fun coverLesen(b: AbsKopieBuch): ByteArray? {
        val roh = pfadOderNull(b.coverDatei ?: return null)
        val name = roh?.fileName?.toString() ?: return null
        if (name == "." || name == "..") return null
        val kandidaten = mutableListOf(coverKopie.resolve(b.id).resolve(name))
        if (roh.isAbsolute && wurzeln.any { roh.startsWith(it.pfad) && roh != it.pfad }) kandidaten.add(roh)
        for (k in kandidaten) {
            if (!Files.isRegularFile(k, LinkOption.NOFOLLOW_LINKS)) continue
            if (k == roh) {
                val real = runCatching { k.toRealPath() }.getOrNull() ?: continue
                if (wurzeln.none { w -> runCatching { real.startsWith(w.pfad.toRealPath()) }.getOrDefault(false) }) continue
            }
            if (Files.size(k) > CoverAblage.MAX_BYTES) continue
            return Files.readAllBytes(k)
        }
        return null
    }

    // --- Spurfolge (Entscheid 10) ---

    fun spuren() {
        for (b in daten.buecher) {
            if (b.id !in buchOk) continue
            val z = bib.zeile(b.id) ?: continue
            val wo = orte.liberWo(z)
            val liber = bib.spuren(b.id)
            if (b.spuren.isEmpty() && liber.isEmpty()) continue
            if (b.spuren.size != liber.size) {
                melden(Art.BLOCKIERT, wo, "spuren", b.spuren.size.toString(), liber.size.toString())
                buchBlockiert += b.id
                continue
            }
            val folge = spurZuordnung(b.spuren, liber, bib.dateien(b.id))
            if (folge == null) {
                melden(Art.BLOCKIERT, wo, "spuren", kurz(b.spuren.joinToString(", ") { it.relPfad }), kurz(liber.joinToString(", ") { it.datei }))
                buchBlockiert += b.id
                continue
            }
            if (folge.map { it.idx } == liber.map { it.idx }) continue
            // In ABS-Folge: idx = ABS-Position, start neu aufsummiert (Libers gemessene Dauer), Kapitel aus ABS.
            var start = 0.0
            val neu = folge.mapIndexed { i, s -> SpurZeile(i, s.datei, start, s.dauer, s.mime).also { start += s.dauer } }
            val kapitel = b.kapitel.mapIndexed { i, k -> KapitelZeile(i, k.start, k.ende, kapitelTitel(k.titel, "Kapitel ${i + 1}")) }
            if (bib.spurenSetzen(b.id, neu, kapitel)) {
                melden(Art.UEBERNOMMEN, wo, "spurfolge", kurz(folge.joinToString(", ") { it.datei }), kurz(liber.joinToString(", ") { it.datei }))
            }
        }
    }

    // --- Fortschritt (Entscheid 11) ---

    fun fortschritt() {
        val nameVon = daten.benutzer.associate { it.id to anzeigeName(it.name) }
        for (f in daten.fortschritte) {
            // Blockierte Benutzer und Bücher stehen schon im Bericht (F10).
            if (f.benutzer !in benutzerOk) continue
            val wer = nameVon[f.benutzer] ?: f.benutzer
            val fehlt = buchFehlt[f.buch]
            if (fehlt != null) {
                // Der Stand geht nicht über (kein Buch in Liber), soll aber sichtbar bleiben, bevor ABS wegfällt:
                // Titel, ID und Position, nie ein Pfad.
                val stand = Lesestand(f.buch, f.anteil, f.locator, f.fertig, f.fertigAm, f.sekunden, f.aktualisiert)
                melden(Art.HINWEIS, wer, "fortschritt", "«${kurz(fehlt.titel ?: "(ohne Titel)")}» (${f.buch}) fehlt in ABS: ${standText(stand)}", "nicht in Liber")
                continue
            }
            if (f.buch in buchBlockiert) continue
            val z = if (f.buch in buchOk) bib.zeile(f.buch) else null
            if (z == null) {
                melden(Art.HINWEIS, wer, "fortschritt", "Buch ${f.buch} fehlt in der Kopie", null)
                continue
            }
            val wo = "$wer: ${orte.liberWo(z)}"
            val stand = Lesestand(f.buch, f.anteil, f.locator, f.fertig, f.fertigAm, f.sekunden, f.aktualisiert)
            val alt = fdb.von(f.benutzer, f.buch)
            if (alt != null && alt.aktualisiert > f.aktualisiert) {
                for ((feld, a, l) in unterschiede(stand, alt)) melden(Art.BEHALTEN, wo, feld, a, l)
                continue
            }
            if (!fdb.uebernehmen(f.benutzer, f.buch, stand, f.dauer, f.begonnen)) continue
            if (alt == null) {
                melden(Art.UEBERNOMMEN, wo, "fortschritt", standText(stand), null)
            } else {
                for ((feld, a, l) in unterschiede(stand, alt)) melden(Art.UEBERNOMMEN, wo, feld, a, l)
            }
        }
    }
}

/** Quelle der übernommenen Cover in der Ablage (`abs.<ext>`). */
private const val COVER_QUELLE = "abs"

/**
 * Libers Spur zu jeder ABS-Spur in ABS-Folge, über `ino` (sonst `metadata.relPath`); null, wenn die Anzahl abweicht
 * oder eine Spur ohne eindeutiges Gegenstück bleibt.
 */
internal fun spurZuordnung(abs: List<AbsKopieSpur>, liber: List<SpurZeile>, dateien: List<DateiZeile>): List<SpurZeile>? {
    if (abs.size != liber.size) return null
    val inoVon = dateien.associate { it.relPfad to it.ino }
    val frei = liber.toMutableList()
    return abs.map { a ->
        val treffer = frei.firstOrNull { s -> a.ino != null && inoVon[s.datei] == a.ino }
            ?: frei.firstOrNull { it.datei == a.relPfad.trimStart('/') }
            ?: return null
        frei.remove(treffer)
        treffer
    }
}

/**
 * Vergleicht den Stand nach dem Anwenden mit der Kopie (Entscheid 12) und liefert nur Hinweise: Format, Dauer,
 * Spurdauer und Kapitelstarts über [SPUR_TOLERANZ_S], Spur-`index` gegen die Array-Folge, Bücher nur in Liber,
 * Stände ohne Buch, ausgeblendete unfertige Stände und je Benutzer «Weiter». Bücher, die [anwenden] blockiert hat
 * (andere Spuranzahl, kein Gegenstück), vergleicht es nicht noch einmal.
 */
internal fun vergleichen(daten: AbsKopieDaten, db: AnfrageDb, wurzeln: List<Wurzel>): List<Abweichung> {
    val bib = BibliothekDb(db)
    val fdb = FortschrittDb(db)
    val konten = KontenDb(db)
    val orte = Orte(wurzeln)
    val aus = mutableListOf<Abweichung>()
    fun hinweis(wo: String, feld: String, abs: String?, liber: String?) {
        aus += Abweichung(Art.HINWEIS, wo, feld, abs, liber)
    }
    val zeilen = LinkedHashMap<String, BuchZeile>().apply { for (z in bib.zeilen()) put(z.buch.id, z) }
    val absIds = daten.buecher.mapTo(HashSet()) { it.id }

    for (b in daten.buecher) {
        val z = zeilen[b.id] ?: continue
        val wo = orte.liberWo(z)
        val format = absFormat(b)
        if (format != z.buch.format) hinweis(wo, "format", format.name, z.buch.format.name)
        val ad = b.dauer?.takeIf { it > 0 }
        val nd = z.buch.dauer?.takeIf { it > 0 }
        if ((ad == null) != (nd == null) || (ad != null && nd != null && abs(ad - nd) > SPUR_TOLERANZ_S)) {
            hinweis(wo, "dauer", ad?.let(::sek), nd?.let(::sek))
        }
        val indizes = b.spuren.map { it.index }
        if (indizes != indizes.sorted()) hinweis(wo, "spurindex", indizes.joinToString(", "), null)
        if (b.spuren.isEmpty()) continue
        val liber = bib.spuren(b.id)
        val folge = spurZuordnung(b.spuren, liber, bib.dateien(b.id)) ?: continue
        b.spuren.forEachIndexed { i, a ->
            if (abs(a.dauer - folge[i].dauer) > SPUR_TOLERANZ_S) hinweis(wo, "spurdauer[$i]", sek(a.dauer), sek(folge[i].dauer))
        }
        // Kapitel, wie die Clients sie sehen: eigene Kapitel, sonst eines je Spur.
        val aStarts = b.kapitel.map { it.start }.ifEmpty { b.spuren.runningFold(0.0) { s, a -> s + a.dauer }.dropLast(1) }
        val kapitel = bib.kapitel(b.id)
        val nStarts = kapitel.map { it.start }.ifEmpty { liber.map { it.start } }
        if (aStarts.size != nStarts.size) {
            hinweis(wo, "kapitel", aStarts.size.toString(), nStarts.size.toString())
        } else {
            aStarts.indices.forEach { i ->
                if (abs(aStarts[i] - nStarts[i]) > SPUR_TOLERANZ_S) hinweis(wo, "kapitelstart[$i]", sek(aStarts[i]), sek(nStarts[i]))
            }
        }
    }
    for (z in zeilen.values) {
        if (z.buch.id !in absIds) hinweis(orte.liberWo(z), "nur in Liber", null, kurz(z.buch.titel))
    }
    if (daten.fortschritteOhneBuch > 0) hinweis("ABS", "fortschritt", "${daten.fortschritteOhneBuch} Stände ohne Buch in der Kopie", null)

    val titelVon = { id: String -> zeilen[id]?.buch?.titel ?: daten.buecher.firstOrNull { it.id == id }?.titel ?: id }
    for (u in daten.benutzer) {
        val name = anzeigeName(u.name)
        val staende = daten.fortschritte.filter { it.benutzer == u.id }
        for (f in staende.filter { it.ausgeblendet && !it.fertig }) {
            val wo = zeilen[f.buch]?.let { orte.liberWo(it) } ?: f.buch
            hinweis("$name: $wo", "ausgeblendet", "in ABS aus «Weiter» ausgeblendet", "in Liber unter «Weiter»")
        }
        if (konten.nachId(u.id) == null) continue
        // ABS: !isFinished && !hideFromContinueListening && angefangen, nach updatedAt absteigend (gleiche Regel, F12).
        val absWeiter = weiterFolgeAbs(staende)
            .let { weiterFolge(it, absIds) }
        val liberWeiter = weiterFolge(fdb.alle(u.id), zeilen.keys)
        if (absWeiter != liberWeiter) {
            hinweis(name, "weiter", kurz(absWeiter.joinToString(", ") { titelVon(it) }), kurz(liberWeiter.joinToString(", ") { titelVon(it) }))
        }
    }
    return aus
}

/** ABS-Stände eines Benutzers als [Lesestand] für die «Weiter»-Regel, ohne ausgeblendete; Gleichstand nach Buch-ID. */
private fun weiterFolgeAbs(staende: List<AbsKopieFortschritt>): List<Lesestand> =
    staende.filter { !it.ausgeblendet }.sortedBy { it.buch }
        .map { Lesestand(it.buch, it.anteil, it.locator, it.fertig, it.fertigAm, it.sekunden, it.aktualisiert) }

/** Format, wie ABS es zeigt: Hörbuch mit Spuren, sonst nach der E-Book-Endung. */
private fun absFormat(b: AbsKopieBuch): BuchFormat =
    if (b.spuren.isNotEmpty()) BuchFormat.HOERBUCH else BuchFormat.ausEndung(b.ebookFormat)

/** «Wurzelname/relpfad» für Liber-Zeilen und Ersatznamen für ABS-Bücher; nie ein absoluter Pfad. */
internal class Orte(private val wurzeln: List<Wurzel>) {
    private val nachId = wurzeln.associateBy { it.id }

    /** Eindeutige Anzeigenamen der Wurzeln (gleicher Ordnername: mit `~<id>`), wie im Schattenbericht. */
    private val namen: Map<Long, String> = run {
        val doppelt = wurzeln.groupBy { it.pfad.fileName?.toString().orEmpty() }.filterValues { it.size > 1 }.keys
        wurzeln.associate { w ->
            val name = w.pfad.fileName?.toString().orEmpty()
            w.id to if (name in doppelt || name.isEmpty()) "$name~${w.id}" else name
        }
    }

    fun liberWo(z: BuchZeile): String = "${namen[z.wurzelId] ?: "?"}/${z.buch.relPfad}"

    fun liberPfad(z: BuchZeile): Path? = nachId[z.wurzelId]?.pfad?.resolve(z.buch.relPfad)

    /** Ein ABS-Buch: relativ zu einer Wurzel, sonst nur der letzte Teil des Pfads. */
    fun absWo(b: AbsKopieBuch): String {
        val p = pfadOderNull(b.pfad)
        if (p != null && p.isAbsolute) {
            for (w in wurzeln) if (p.startsWith(w.pfad) && p != w.pfad) return "${namen.getValue(w.id)}/${w.pfad.relativize(p)}"
        }
        return "(nur ABS) ${p?.fileName?.toString() ?: b.id}"
    }
}

private fun pfadOderNull(text: String): Path? = try {
    if (text.isBlank()) null else Paths.get(text).normalize()
} catch (e: InvalidPathException) {
    null
}

/** Lexikalischer und real aufgelöster Pfadschlüssel (wie der ABS-ID-Index). */
private fun schluessel(p: Path): Set<String> =
    if (!p.isAbsolute) emptySet() else setOfNotNull(pfadSchluessel(p), runCatching { p.toRealPath() }.getOrNull()?.let(::pfadSchluessel))

private fun anzeigeName(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC).trim()

private fun kontoText(name: String, typ: KontoTyp, r: Rechte, aktiv: Boolean): String {
    val rechte = listOfNotNull("ändern".takeIf { r.aendern }, "löschen".takeIf { r.loeschen }, "hochladen".takeIf { r.hochladen })
    val art = if (typ == KontoTyp.ADMIN) "admin" else "normal" + if (rechte.isEmpty()) "" else " (${rechte.joinToString(", ")})"
    return "$name, $art, ${if (aktiv) "aktiv" else "inaktiv"}"
}

private fun kontoText(k: Konto): String =
    kontoText(k.name, k.typ, Rechte(k.typ == KontoTyp.ADMIN, k.darfAendern, k.darfLoeschen, k.darfHochladen), k.aktiv)

private fun reihenText(reihen: List<Reihe>): String = reihen.joinToString(", ") { r -> if (r.folge != null) "${r.name} #${r.folge}" else r.name }

/** Felder, in denen [abs] und [liber] sich unterscheiden: (Feld, ABS-Wert, Liber-Wert). */
private fun unterschiede(abs: Lesestand, liber: Lesestand): List<Triple<String, String?, String?>> = buildList {
    if (abs.anteil != liber.anteil) add(Triple("anteil", anteil(abs.anteil), anteil(liber.anteil)))
    if (abs.locator != liber.locator) add(Triple("locator", abs.locator?.let(::kurz), liber.locator?.let(::kurz)))
    if (abs.fertig != liber.fertig) add(Triple("fertig", jaNein(abs.fertig), jaNein(liber.fertig)))
    if (abs.sekunden != liber.sekunden) add(Triple("sekunden", abs.sekunden?.let(::sek), liber.sekunden?.let(::sek)))
}

private fun standText(l: Lesestand): String =
    listOfNotNull("Anteil ${anteil(l.anteil)}", l.sekunden?.let { "${sek(it)} s" }, "fertig".takeIf { l.fertig }).joinToString(", ")

private fun anteil(a: Double): String = String.format(Locale.ROOT, "%.3f", a)

private fun sek(s: Double): String = String.format(Locale.ROOT, "%.1f", s)

private fun jaNein(b: Boolean) = if (b) "ja" else "nein"

/** Kürzt lange Werte für den Bericht (Beschreibungen, Locator) auf höchstens [max] Zeichen. */
private fun kurz(s: String, max: Int = 120): String = if (s.length <= max) s else s.take(max - 1) + "…"

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
