package app.liber.server.verwaltung.eigen

import app.liber.server.backend.Konflikt
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.verwaltung.BIBLIOTHEK_NICHT_ERREICHBAR
import app.liber.server.verwaltung.EINTRAG_GEAENDERT
import app.liber.server.verwaltung.INZWISCHEN_GEAENDERT
import app.liber.server.verwaltung.NUR_BUCH_BIBLIOTHEKEN
import app.liber.server.verwaltung.beschreibungAlsHtml
import app.liber.server.verwaltung.bibliothekWirktOffline
import app.liber.server.verwaltung.doppelteGruppen
import app.liber.server.verwaltung.htmlZuText
import app.liber.server.verwaltung.anbieter.AnbieterTreffer
import app.liber.server.verwaltung.metadatenPruefen
import app.liber.shared.EntfernGrund
import app.liber.shared.IgnoriertInfo
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import app.liber.shared.TrefferFeld
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.liber.server.verwaltung.eigen.NativeVerwaltung")

/** Felder in `buch.von_hand`, die die Verwaltung sperrt (Entscheid 13); dieselben Namen kennt der Scanner. */
private object Gesperrt {
    const val TITEL = "titel"
    const val AUTOREN = "autoren"
    const val REIHEN = "reihen"
    const val BESCHREIBUNG = "beschreibung"
    const val COVER = "cover"
}

/** Quellen eines Covers von Hand: hochgeladen (Task 12) oder aus einem Treffer übernommen (Task 14b). */
private val COVER_QUELLEN = setOf("hochgeladen", "abgleich")

/** 422: Das Ergebnis einer Übernahme besteht [metadatenPruefen] nicht; [feld] ist das erste ungültige Feld. */
class TrefferUngueltig(val feld: String) : Exception("Ungültig: $feld")

/**
 * Verwaltung der eigenen Bibliothek unter eigenen Konten (Entscheid 15): Eintrag entfernen (`fehlt`/`doppelt`) mit
 * denselben Prüfungen wie unter ABS, Ignorierliste lesen und zurücknehmen. Entfernen löscht nur die Zeile samt
 * Fortschritt und Cover, nie Dateien; die Ignorierliste hält das Buch beim nächsten Scan draussen. Dazu Metadaten
 * bearbeiten und Cover setzen (Entscheid 13): Was von Hand geändert wurde, steht danach in `von_hand` und übersteht
 * jeden Scan. Die Rechte und die Sichtbarkeit des Buchs prüfen die Routen.
 */
class NativeVerwaltung(
    private val db: BibliothekDb,
    private val cover: CoverAblage,
    private val scanner: Scanner?,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    /** Prüfung und Entfernen unter einer Sperre: Zwei Anfragen auf beide Einträge eines Paars entfernen nicht beide. */
    private val sperre = Mutex()

    /** Für den Scan nach dem Zurücknehmen; endet mit [scansBeenden]. */
    private val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Bricht angestossene Scans ab (beim Beenden des Dienstes). */
    fun scansBeenden() = scanScope.cancel()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    /**
     * Entfernt den Eintrag [id], wenn [grund] frisch noch gilt; [alle] sind die Bücher, die der Aufrufer sieht.
     * - `fehlt`: Das Buch muss fehlen oder ungültig sein ([EINTRAG_GEAENDERT]), für den Aufrufer sichtbar sein
     *   ([NUR_BUCH_BIBLIOTHEKEN]), und seine Wurzel darf nicht offline wirken ([BIBLIOTHEK_NICHT_ERREICHBAR]).
     * - `doppelt`: Das Buch muss in einer Gruppe Doppelter stehen ([EINTRAG_GEAENDERT]).
     * Geprüft wird gegen den aktuellen Stand der Datenbank, eingeschränkt auf die IDs aus [alle]. Wirft [Konflikt]
     * bzw. [NichtGefunden] für eine unbekannte ID. Danach: Ignorierliste, Zeile weg, Cover weg.
     */
    suspend fun eintragEntfernen(id: String, grund: EntfernGrund, alle: List<Buch>) {
        sperre.withLock {
            val z = io { db.zeile(id) } ?: throw NichtGefunden()
            val sichtbar = alle.mapTo(HashSet()) { it.id }
            val frisch = io { db.alle() }.filter { it.id in sichtbar }
            when (grund) {
                EntfernGrund.FEHLT -> {
                    if (z.fehltSeit == null && !z.buch.ungueltig) throw Konflikt(EINTRAG_GEAENDERT)
                    val b = frisch.firstOrNull { it.id == id } ?: throw Konflikt(NUR_BUCH_BIBLIOTHEKEN)
                    if (bibliothekWirktOffline(frisch, b.gruppe)) throw Konflikt(BIBLIOTHEK_NICHT_ERREICHBAR)
                }
                EntfernGrund.DOPPELT -> {
                    if (doppelteGruppen(frisch).none { g -> g.any { it.id == id } }) throw Konflikt(EINTRAG_GEAENDERT)
                }
            }
            io {
                db.ignorieren(z, grund.name.lowercase(), uhr())
                db.buchLoeschen(id)
            }
            log.info("Eintrag {} entfernt ({}), steht auf der Ignorierliste", id, grund.name.lowercase())
        }
        try {
            io { cover.entfernen(id) }
        } catch (e: Exception) {
            log.warn("Cover von {} nicht entfernt: {}", id, e.toString())
        }
    }

    /** Bearbeitbarer Stand des Buchs [id] wie unter ABS; `stand` ist `geaendert`. [NichtGefunden] bei unbekannter ID. */
    suspend fun metadaten(id: String): MetadatenStand = io { db.zeile(id) }?.zuMetadatenStand() ?: throw NichtGefunden()

    /**
     * Übernimmt [neu] (muss `metadatenPruefen` bestanden haben), wenn `neu.stand` noch gilt, sonst [Konflikt]
     * [INZWISCHEN_GEAENDERT]. Nur Felder, die sich gegenüber dem gespeicherten Stand ändern, werden geschrieben und
     * kommen in `von_hand`; ändert sich nichts, bleibt auch der Stand. Die erste Reihe wird ersetzt, die übrigen
     * bleiben (wie unter ABS). Lesen, Prüfen und Schreiben laufen in einer Transaktion unter der Sperre des Scanners.
     */
    suspend fun metadatenSetzen(id: String, neu: MetadatenAendern): MetadatenStand {
        val z = io { db.vonHandAendern(id, neu.stand, uhr()) { alt -> alt.mit(neu) } } ?: throw Konflikt(INZWISCHEN_GEAENDERT)
        return z.zuMetadatenStand()
    }

    /**
     * Speichert [bytes] (schon geprüft, siehe `coverEndung`) als Cover der Quelle [quelle] (`hochgeladen` oder
     * `abgleich`) und setzt es samt Hash am Buch [id]; `cover` kommt in `von_hand`, der Stand wächst. Das alte
     * Original bleibt liegen, bis ein anderes derselben Quelle es ersetzt.
     */
    suspend fun coverSetzen(id: String, bytes: ByteArray, quelle: String) {
        require(quelle in COVER_QUELLEN) { "Ungültige Cover-Quelle" }
        io { db.zeile(id) } ?: throw NichtGefunden()
        val info = io { cover.speichern(id, bytes, quelle) } ?: throw IllegalArgumentException("Kein gültiges Bild")
        io {
            db.vonHandAendern(id, null, uhr()) { alt ->
                alt.copy(cover = info.datei, coverHash = info.hash, vonHand = alt.vonHand + Gesperrt.COVER)
            }
        }
        log.info("Cover von {} von Hand gesetzt ({})", id, quelle)
    }

    /**
     * Übernimmt die gewählten [felder] des Treffers [t] (Entscheid 13), wenn [stand] noch gilt, sonst [Konflikt]
     * [INZWISCHEN_GEAENDERT]. Das Ergebnis ist das Formular aus [mitTreffer] und muss [metadatenPruefen] bestehen,
     * sonst [TrefferUngueltig] ohne Änderung. Wie beim Bearbeiten kommen nur geänderte Textfelder in `von_hand`.
     *
     * Das Cover ([coverBytes], schon über die Vorschau geholt und geprüft) wird nur gespeichert, wenn `COVER` gewählt
     * ist und der Treffer es erlaubt: bei `!t.coverSpeicherbar` (iTunes) wird `COVER` still übergangen. Gespeichert
     * wird es erst nach Stand- und Feldprüfung innerhalb derselben Transaktion (Quelle `abgleich`, `cover` in
     * `von_hand`), damit ein abgelehnter Versuch das gespeicherte Original nicht überschreibt.
     */
    suspend fun trefferUebernehmen(
        id: String,
        t: AnbieterTreffer,
        felder: Set<TrefferFeld>,
        stand: Long,
        coverBytes: ByteArray?,
    ): MetadatenStand {
        val bild = coverBytes?.takeIf { TrefferFeld.COVER in felder && t.coverSpeicherbar }
        val z = io {
            db.vonHandAendern(id, stand, uhr()) { alt ->
                val neu = alt.zuMetadatenStand().mitTreffer(t, felder)
                metadatenPruefen(neu)?.let { throw TrefferUngueltig(it) }
                val text = alt.mit(neu)
                if (bild == null) return@vonHandAendern text
                // Unter der Sperre der Datenbank, aber höchstens MAX_COVER_BYTES: kurz genug.
                val info = cover.speichern(id, bild, "abgleich") ?: throw IllegalArgumentException("Kein gültiges Bild")
                text.copy(cover = info.datei, coverHash = info.hash, vonHand = text.vonHand + Gesperrt.COVER)
            }
        } ?: throw Konflikt(INZWISCHEN_GEAENDERT)
        log.info("Treffer für {} übernommen ({})", id, felder.joinToString(",") { it.name.lowercase() })
        return z.zuMetadatenStand()
    }

    /** Die Ignorierliste für die Oberfläche; `art` ist die Art der Wurzel (`buecher`, `hoerbuecher`). */
    suspend fun ignoriertListe(): List<IgnoriertInfo> = io {
        val arten = db.wurzeln().associate { it.id to it.art.name.lowercase() }
        db.ignoriert().map { e ->
            IgnoriertInfo(id = e.id, pfad = e.relPfad, art = arten[e.wurzelId] ?: "unbekannt", titel = e.titel, grund = e.grund, seit = e.seit)
        }
    }

    /** Nimmt den Eintrag [id] von der Ignorierliste ([NichtGefunden], wenn es ihn nicht gibt) und stösst einen Scan an. */
    suspend fun ignoriertZuruecknehmen(id: Long) {
        io { db.ignoriertEntfernen(id) } ?: throw NichtGefunden()
        log.info("Eintrag {} der Ignorierliste zurückgenommen", id)
        val s = scanner ?: return
        try {
            s.anstossen(scanScope)
        } catch (e: NichtVerfuegbar) {
            // Scan gesperrt: Der Eintrag ist trotzdem weg, das Buch kommt mit dem nächsten möglichen Scan.
            log.warn("Scan nach dem Zurücknehmen nicht möglich: {}", e.message)
        }
    }
}

/** Wie `AbsItem.zuMetadatenStand`: erste Reihe, Beschreibung als Text, `stand` = `geaendert`. */
private fun BuchZeile.zuMetadatenStand(): MetadatenStand {
    val erste = buch.reihen.firstOrNull()
    return MetadatenStand(
        buchId = buch.id,
        titel = buch.titel,
        autoren = buch.autoren,
        reihe = erste?.name,
        reihenNummer = erste?.folge,
        beschreibung = buch.beschreibung,
        stand = buch.geaendert,
    )
}

/**
 * Das Formular, das die Übernahme der [felder] aus [t] auf diesen Stand ergäbe (wie `trefferPatch` unter ABS):
 * Was der Treffer nicht hat, bleibt wie es ist und wird nie geleert. `COVER` ändert hier nichts.
 * - `TITEL` → Titel; `AUTOREN` → Autoren, wenn der Treffer welche hat.
 * - `REIHE` → erste Reihe samt Nummer (ohne Nummer im Treffer: ohne Nummer), wenn der Treffer eine Reihe hat.
 * - `BESCHREIBUNG` → Beschreibung (beim Anbieter schon Text, siehe `AnbieterTreffer`).
 */
internal fun MetadatenStand.mitTreffer(t: AnbieterTreffer, felder: Set<TrefferFeld>): MetadatenAendern {
    val titel = t.titel.takeIf { TrefferFeld.TITEL in felder && it.isNotBlank() } ?: titel
    val autoren = t.autoren.takeIf { TrefferFeld.AUTOREN in felder && it.isNotEmpty() } ?: autoren
    val mitReihe = TrefferFeld.REIHE in felder && !t.reihe.isNullOrBlank()
    val beschreibung = t.beschreibung.takeIf { TrefferFeld.BESCHREIBUNG in felder && !it.isNullOrBlank() } ?: beschreibung
    return MetadatenAendern(
        titel = titel,
        autoren = autoren,
        reihe = if (mitReihe) t.reihe else reihe,
        reihenNummer = if (mitReihe) t.reihenNummer else reihenNummer,
        beschreibung = beschreibung,
        stand = stand,
    )
}

/**
 * Die Zeile mit den geänderten Feldern aus [neu] (wie `mediaPatch` unter ABS); jedes geänderte Feld kommt in
 * `von_hand`. Unverändert gibt sie sich selbst zurück.
 * - Titel und Autoren nach `trim`.
 * - Reihe: ohne Reihe im Formular fällt nur die erste weg; sonst wird die erste ersetzt, eine gleichnamige weiter
 *   hinten (ohne Gross-/Kleinschreibung) fällt weg, die übrigen bleiben.
 * - Beschreibung verglichen, wie Liber sie zeigt; geändert als Text und als [beschreibungAlsHtml], geleert als null.
 */
private fun BuchZeile.mit(neu: MetadatenAendern): BuchZeile {
    var b = buch
    var html = beschreibungHtml
    val hand = vonHand.toMutableSet()

    val titel = neu.titel.trim()
    if (titel != b.titel.trim()) {
        b = b.copy(titel = titel)
        hand += Gesperrt.TITEL
    }
    val autoren = neu.autoren.map { it.trim() }
    if (autoren != b.autoren) {
        b = b.copy(autoren = autoren)
        hand += Gesperrt.AUTOREN
    }
    val reihe = neu.reihe?.trim().orEmpty()
    val nummer = neu.reihenNummer?.trim()?.takeIf { it.isNotEmpty() }
    val erste = b.reihen.firstOrNull()
    val reihen = when {
        reihe.isEmpty() -> if (b.reihen.isNotEmpty()) b.reihen.drop(1) else null
        erste != null && erste.name == reihe && erste.folge == nummer -> null
        else -> listOf(Reihe(reihe, nummer)) + b.reihen.drop(1).filterNot { it.name.equals(reihe, ignoreCase = true) }
    }
    if (reihen != null) {
        b = b.copy(reihen = reihen)
        hand += Gesperrt.REIHEN
    }
    val text = neu.beschreibung.orEmpty().replace("\r\n", "\n").trim()
    val bisher = b.beschreibung.orEmpty()
    val angezeigt = htmlZuText(beschreibungAlsHtml(text))
    if (angezeigt != bisher) {
        if (text.isBlank()) {
            b = b.copy(beschreibung = null)
            html = null
        } else {
            b = b.copy(beschreibung = angezeigt)
            html = beschreibungAlsHtml(text)
        }
        hand += Gesperrt.BESCHREIBUNG
    }
    if (b == buch && html == beschreibungHtml) return this
    return copy(buch = b, beschreibungHtml = html, vonHand = hand)
}
