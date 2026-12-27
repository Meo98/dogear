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
import java.io.FileOutputStream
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

    /** Buchdatei ab Byte [ab] (0 = ganz); [ziel] erfährt den tatsächlichen [Beginn] und liefert den Strom. */
    suspend fun dateiLaden(id: String, ab: Long, ziel: (Beginn) -> OutputStream)
    suspend fun seiteLaden(id: String, index: Int, ziel: OutputStream)

    /** Audiodatei ab Byte [ab], wie [dateiLaden]. */
    suspend fun spurLaden(id: String, index: Int, ab: Long, ziel: (Beginn) -> OutputStream)
    suspend fun coverLaden(id: String, ziel: OutputStream)
}

/**
 * Beginn einer Übertragung: [ab] = erstes geliefertes Byte (0 = von vorn, auch wenn ein Fortsetzen
 * verlangt war), [gesamt] = Länge der ganzen Datei (null = unbekannt).
 */
data class Beginn(val ab: Long, val gesamt: Long?)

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
 * Fertige Seiten und Spuren werden beim Fortsetzen übersprungen. Grosse Dateien (EPUB, PDF, Spuren)
 * hinterlassen nach einem Abbruch `<name>.rest`; der nächste Lauf übernimmt ihn und setzt per Range fort.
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
        if (ziel.isFile && (erwartet == null || ziel.length() == erwartet)) {
            restDatei(ziel).delete()
            return
        }
        fortsetzbarLaden(ziel, { it }, anteil) { ab, aus -> quelle.dateiLaden(id, ab, aus) }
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
                fortsetzbarLaden(ziel, { (nr + it) / gesamt }, anteil) { ab, aus -> quelle.spurLaden(id, spur.index, ab, aus) }
            } else {
                restDatei(ziel).delete()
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

    private fun restDatei(ziel: File) = File(ziel.parentFile, ziel.name + REST)

    /**
     * Wie [speichern], aber fortsetzbar: einen liegen gebliebenen `.rest` erst in die eigene Teil-Datei
     * umbenennen (so bekommt ihn nur ein Lauf) und ab seiner Länge weiterladen. Liefert der Server von
     * vorn, wird die Teil-Datei geleert. Scheitert der Lauf, wird der Strom geschlossen und das Geladene
     * wieder zu `.rest` – danach schreibt dieser Lauf nichts mehr hinein.
     */
    private suspend fun fortsetzbarLaden(
        ziel: File,
        gesamtAnteil: (Float) -> Float,
        anteil: suspend (Float) -> Unit,
        laden: suspend (ab: Long, ziel: (Beginn) -> OutputStream) -> Unit,
    ) {
        val rest = restDatei(ziel)
        val teil = File.createTempFile(ziel.name + ".", TEIL, ziel.parentFile)
        if (rest.isFile) rest.renameTo(teil)
        var datei: FileOutputStream? = null
        var gepuffert: OutputStream? = null
        var fertig = false
        try {
            mitBruchteil(gesamtAnteil, anteil) { zaehler ->
                laden(teil.length()) { beginn ->
                    zaehler.beginn(beginn)
                    gepuffert?.close()
                    val d = FileOutputStream(teil, beginn.ab > 0).also { datei = it }
                    zaehler.um(d.buffered().also { gepuffert = it })
                }
                zaehler.vollstaendig()
            }
            val d = datei ?: FileOutputStream(teil, true).also { datei = it }
            gepuffert?.flush()
            d.fd.sync()
            d.close()
            if (!teil.renameTo(ziel)) throw IOException("Umbenennen nach ${ziel.name} fehlgeschlagen")
            fertig = true
        } finally {
            runCatching { gepuffert?.close() }
            runCatching { datei?.close() }
            if (!fertig) {
                if (teil.length() > 0) teil.renameTo(rest) else teil.delete()
            }
        }
    }

    /** Zählt geschriebene Bytes einer Datei mit bekannter Länge. */
    private class Zaehler {
        private val geschrieben = AtomicLong(0)

        @Volatile
        private var gesamt: Long? = null

        /** Neue Übertragung: zählt ab [Beginn.ab] (schon auf der Platte) bis [Beginn.gesamt]. */
        fun beginn(b: Beginn) {
            gesamt = b.gesamt
            geschrieben.set(b.ab)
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
            FileOutputStream(teil).use { datei ->
                val aus = datei.buffered()
                schreiben(aus)
                aus.flush()
                // Erst auf die Platte, dann umbenennen: nach einem Absturz ist die fertige Datei nie leer.
                datei.fd.sync()
            }
            if (!teil.renameTo(ziel)) throw IOException("Umbenennen nach ${ziel.name} fehlgeschlagen")
        } finally {
            teil.delete()
        }
    }
}
