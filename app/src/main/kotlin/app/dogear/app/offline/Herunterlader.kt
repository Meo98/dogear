package app.dogear.app.offline

import app.dogear.app.daten.ApiFehler
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat
import app.dogear.shared.ComicInhalt
import app.dogear.shared.DogearJson
import app.dogear.shared.Fortschritt
import app.dogear.shared.HoerbuchInhalt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

/** Was der [Herunterlader] vom Server braucht ([app.dogear.app.daten.ServerApi] implementiert es). */
interface DownloadQuelle {
    suspend fun buch(id: String): BuchDetail
    suspend fun comicInhalt(id: String): ComicInhalt
    suspend fun hoerbuch(id: String): HoerbuchInhalt
    suspend fun fortschritt(id: String): Fortschritt?
    suspend fun dateiLaden(id: String, ziel: OutputStream, laenge: (Long?) -> Unit = {})
    suspend fun seiteLaden(id: String, index: Int, ziel: OutputStream)
    suspend fun spurLaden(id: String, index: Int, ziel: OutputStream, laenge: (Long?) -> Unit = {})
    suspend fun coverLaden(id: String, ziel: OutputStream)
}

/** Vor dem Laden: auf der Platte ist weniger frei als Buch plus Reserve. */
class ZuWenigSpeicher(val frei: Long) : Exception("Zu wenig Speicher (frei: ${groesseText(frei)})")

/** Reserve, die nach einem Download frei bleiben soll. */
private const val RESERVE = 200_000_000L

/** Comic-Seiten, die gleichzeitig geladen werden. */
private const val PARALLELE_SEITEN = 2

/** Teil-Dateien, die so lange unverändert liegen, stammen von einem abgebrochenen Lauf. */
private const val ALTE_TEILE_MS = 10 * 60 * 1000L

/** Wie oft der Anteil während einer laufenden Datei gemeldet wird. */
private const val MELDE_TAKT_MS = 250L

/**
 * Lädt ein Buch nach `<ordner>/<buchId>/` (Layout siehe [DownloadAblage]). Jede Datei entsteht als
 * eigene Teil-Datei `<name>.<zufall>.teil` dieses Laufs (zwei überlappende Läufe nach REPLACE teilen
 * sich nie eine) und wird erst vollständig umbenannt; ist die Länge bekannt, muss sie stimmen.
 * Fertige Seiten und Spuren werden beim Fortsetzen übersprungen.
 */
class Herunterlader(
    private val quelle: DownloadQuelle,
    private val ordner: File,
    private val freierSpeicher: () -> Long,
    private val merken: suspend (String, Fortschritt?) -> Unit,
) {
    /** Lädt [detail] vollständig; [anteil] bekommt 0..1. Liefert die Bytes auf der Platte. */
    suspend fun laden(detail: BuchDetail, anteil: suspend (Float) -> Unit): Long = withContext(Dispatchers.IO) {
        val id = detail.kurz.id
        if (!SICHERER_NAME.matches(id)) throw ApiFehler.Server("Ungültige Buchkennung")
        val frei = freierSpeicher()
        if (frei < (detail.dateiGroesse ?: 0L) + RESERVE) throw ZuWenigSpeicher(frei)

        val buch = File(ordner, id).also { it.mkdirs() }
        alteTeileWeg(buch)
        speichern(File(buch, DETAIL)) { it.write(DogearJson.encodeToString(BuchDetail.serializer(), detail).toByteArray()) }
        coverLaden(id, File(buch, COVER))

        when (detail.kurz.format) {
            BuchFormat.EPUB -> dateiLaden(id, File(buch, EPUB), detail.dateiGroesse, anteil)
            BuchFormat.PDF -> dateiLaden(id, File(buch, PDF), detail.dateiGroesse, anteil)
            BuchFormat.CBR, BuchFormat.CBZ -> comicLaden(id, buch, anteil)
            BuchFormat.HOERBUCH -> hoerbuchLaden(id, buch, anteil)
            BuchFormat.ANDERES -> throw ApiFehler.Server("Dieses Format lässt sich nicht laden")
        }
        anteil(1f)
        merken(id, quelle.fortschritt(id))
        buch.walk().filter { it.isFile }.sumOf { it.length() }
    }

    /** Cover ist Beiwerk: Fehler werden ignoriert. */
    private suspend fun coverLaden(id: String, ziel: File) {
        if (ziel.exists()) return
        try {
            speichern(ziel) { quelle.coverLaden(id, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Ohne Cover geht es auch.
        }
    }

    /** Eine vorhandene Datei gilt nur als fertig, wenn ihre Grösse zu [erwartet] passt (falls bekannt). */
    private suspend fun dateiLaden(id: String, ziel: File, erwartet: Long?, anteil: suspend (Float) -> Unit) {
        if (ziel.isFile && (erwartet == null || ziel.length() == erwartet)) return
        mitBruchteil({ it }, anteil) { zaehler ->
            speichern(ziel) { aus ->
                quelle.dateiLaden(id, zaehler.um(aus), zaehler::laenge)
                zaehler.vollstaendig()
            }
        }
    }

    private suspend fun comicLaden(id: String, buch: File, anteil: suspend (Float) -> Unit) {
        val inhalt = quelle.comicInhalt(id)
        speichern(File(buch, INHALT)) { it.write(DogearJson.encodeToString(ComicInhalt.serializer(), inhalt).toByteArray()) }
        val seiten = File(buch, SEITEN).also { it.mkdirs() }
        val gesamt = inhalt.seiten.size
        if (gesamt == 0) return
        val offen = inhalt.seiten.filter { !File(seiten, seitenName(it.index)).exists() }
        var fertig = gesamt - offen.size
        val zaehlerSperre = Mutex()
        anteil(fertig.toFloat() / gesamt)
        val gleichzeitig = Semaphore(PARALLELE_SEITEN)
        coroutineScope {
            for (seite in offen) {
                launch {
                    gleichzeitig.withPermit {
                        speichern(File(seiten, seitenName(seite.index))) { quelle.seiteLaden(id, seite.index, it) }
                    }
                    zaehlerSperre.withLock {
                        fertig++
                        anteil(fertig.toFloat() / gesamt)
                    }
                }
            }
        }
    }

    private suspend fun hoerbuchLaden(id: String, buch: File, anteil: suspend (Float) -> Unit) {
        val inhalt = quelle.hoerbuch(id)
        speichern(File(buch, INHALT)) { it.write(DogearJson.encodeToString(HoerbuchInhalt.serializer(), inhalt).toByteArray()) }
        val spuren = File(buch, SPUREN).also { it.mkdirs() }
        val gesamt = inhalt.spuren.size
        if (gesamt == 0) return
        for ((nr, spur) in inhalt.spuren.withIndex()) {
            val ziel = File(spuren, spurName(spur.index))
            if (!ziel.exists()) {
                mitBruchteil({ (nr + it) / gesamt }, anteil) { zaehler ->
                    speichern(ziel) { aus ->
                        quelle.spurLaden(id, spur.index, zaehler.um(aus), zaehler::laenge)
                        zaehler.vollstaendig()
                    }
                }
            }
            anteil((nr + 1).toFloat() / gesamt)
        }
    }

    /**
     * Führt [block] aus und meldet unterdessen regelmässig den Bruchteil der laufenden Datei
     * (geschriebene Bytes / Content-Length), umgerechnet über [gesamtAnteil].
     */
    private suspend fun mitBruchteil(
        gesamtAnteil: (Float) -> Float,
        anteil: suspend (Float) -> Unit,
        block: suspend (Zaehler) -> Unit,
    ) {
        val zaehler = Zaehler()
        coroutineScope {
            val melder = launch {
                while (true) {
                    delay(MELDE_TAKT_MS)
                    zaehler.bruchteil()?.let { anteil(gesamtAnteil(it)) }
                }
            }
            try {
                block(zaehler)
            } finally {
                melder.cancel()
            }
        }
    }

    /** Zählt geschriebene Bytes einer Datei mit bekannter Länge. */
    private class Zaehler {
        private val geschrieben = AtomicLong(0)

        @Volatile
        private var gesamt: Long? = null

        fun laenge(l: Long?) {
            gesamt = l
        }

        fun bruchteil(): Float? {
            val g = gesamt ?: return null
            if (g <= 0) return null
            return (geschrieben.get().toFloat() / g).coerceIn(0f, 1f)
        }

        /** Weniger Bytes als angekündigt: Verbindung abgerissen, die Datei ist nicht fertig. */
        fun vollstaendig() {
            val g = gesamt ?: return
            if (geschrieben.get() != g) throw ApiFehler.NichtErreichbar
        }

        fun um(ziel: OutputStream): OutputStream = object : FilterOutputStream(ziel) {
            override fun write(b: Int) {
                out.write(b)
                geschrieben.incrementAndGet()
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                geschrieben.addAndGet(len.toLong())
            }
        }
    }

    /** Liegen gebliebene Teil-Dateien eines abgebrochenen Laufs entfernen (laufende sind frisch). */
    private fun alteTeileWeg(buch: File) {
        val grenze = System.currentTimeMillis() - ALTE_TEILE_MS
        buch.walk().filter { it.isFile && it.name.endsWith(TEIL) && it.lastModified() < grenze }.forEach { it.delete() }
    }

    /** Erst in eine eigene Teil-Datei schreiben, dann umbenennen: eine fertige Datei ist immer vollständig. */
    private suspend fun speichern(ziel: File, schreiben: suspend (OutputStream) -> Unit) {
        val teil = File.createTempFile(ziel.name + ".", TEIL, ziel.parentFile)
        try {
            teil.outputStream().buffered().use { schreiben(it) }
            if (!teil.renameTo(ziel)) throw IOException("Umbenennen nach ${ziel.name} fehlgeschlagen")
        } finally {
            teil.delete()
        }
    }
}
