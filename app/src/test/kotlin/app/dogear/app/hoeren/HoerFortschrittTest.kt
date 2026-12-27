package app.dogear.app.hoeren

import app.dogear.app.daten.ApiFehler
import app.dogear.app.daten.sync.FortschrittWeg
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HoerFortschrittTest {
    private val gespeichert = mutableListOf<FortschrittSetzen>()
    private val ausdruecklich = mutableListOf<Boolean>()
    private var jetzt = 1_000_000L

    private fun TestScope.fortschritt() = HoerFortschritt(
        speichern = { f, a -> gespeichert += f; ausdruecklich += a },
        uhr = { jetzt },
        scope = this,
    )

    /** Spielt [sekunden] Sekunden im Sekundentakt ab, beginnend bei [ab]. */
    private fun TestScope.abspielen(f: HoerFortschritt, ab: Double, sekunden: Int, dauer: Double = 1000.0) {
        for (i in 1..sekunden) {
            jetzt += 1000
            f.position(ab + i, dauer, laeuft = true)
            runCurrent()
        }
    }

    @Test
    fun speichertAlle15Sekunden() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 10.0, sekunden = 60)
        // Nach 15, 30, 45, 60 s Wiedergabe.
        assertEquals(listOf(25.0, 40.0, 55.0, 70.0), gespeichert.map { it.sekunden })
        val erster = gespeichert.first()
        assertEquals(1000.0, erster.dauer)
        assertEquals(0.025, erster.anteil, 1e-9)
        assertNull(erster.locator)
        assertNull(erster.fertig)
    }

    @Test
    fun pauseSpeichertSofort() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 0.0, sekunden = 20) // speichert bei 15 s
        gespeichert.clear()
        jetzt += 300
        f.position(20.3, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(20.3), gespeichert.map { it.sekunden })
        // Pause ohne neue Position speichert nicht doppelt.
        f.pause()
        runCurrent()
        assertEquals(1, gespeichert.size)
    }

    @Test
    fun sprungSpeichertSofort() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 0.0, sekunden = 7)
        f.position(500.0, 1000.0, laeuft = true)
        f.sprung(7.0, 500.0)
        runCurrent()
        assertEquals(listOf(500.0), gespeichert.map { it.sekunden })
        assertEquals(listOf(false), ausdruecklich)
    }

    @Test
    fun beendenSpeichertSofort() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 0.0, sekunden = 22) // speichert bei 15 s
        gespeichert.clear()
        val job = f.beenden()
        runCurrent()
        assertEquals(listOf(22.0), gespeichert.map { it.sekunden })
        // Der Dienst wartet beim Beenden auf diesen Job.
        assertTrue(job!!.isCompleted)
    }

    @Test
    fun ersteFuenfSekundenSpeichernNicht() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 100.0, sekunden = 4)
        f.pause()
        f.sprung(104.0, 100.0)
        assertNull(f.beenden())
        runCurrent()
        assertTrue(gespeichert.isEmpty(), "in den ersten 5 s darf nichts gespeichert werden: $gespeichert")
        jetzt += 1000 // jetzt 5 s nach dem Start
        f.position(105.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(105.0), gespeichert.map { it.sekunden })
    }

    @Test
    fun fertigNurAmEndeDerLetztenSpur() = runTest {
        val f = fortschritt()
        jetzt += 6000
        // Auch kurz vor Schluss nie fertig: das entscheidet ABS selbst (< 10 s Rest).
        f.position(999.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        f.ende(1000.0)
        runCurrent()
        assertEquals(listOf(null, true), gespeichert.map { it.fertig })
        assertEquals(1000.0, gespeichert.last().sekunden)
        assertEquals(1.0, gespeichert.last().anteil, 1e-9)
        // Wird danach weitergehört (zurückgespult), geht kein fertig mehr mit.
        jetzt += 1000
        f.position(500.0, 1000.0, laeuft = false)
        f.sprung(1000.0, 500.0)
        runCurrent()
        assertNull(gespeichert.last().fertig)
    }

    @Test
    fun startpositionNachServerstand() {
        fun stand(sek: Double?, fertig: Boolean) = Fortschritt("b", 0.0, null, fertig, 0L, sek)
        assertEquals(0.0, startSekunden(null, 1000.0))
        assertEquals(420.0, startSekunden(stand(420.0, false), 1000.0))
        // Fertig und am Schluss: von vorn.
        assertEquals(0.0, startSekunden(stand(995.0, true), 1000.0))
        assertEquals(0.0, startSekunden(stand(990.0, true), 1000.0))
        // Fertig markiert, aber noch nicht am Schluss (z. B. von Hand markiert): an der Position.
        assertEquals(400.0, startSekunden(stand(400.0, true), 1000.0))
        assertEquals(0.0, startSekunden(stand(null, false), 1000.0))
    }

    @Test
    fun fortschrittNichtLesbarHeisstNichtAbspielen() = runTest {
        assertEquals(StartStand.Bei(0.0), startStand(1000.0) { null })
        assertEquals(StartStand.Bei(42.0), startStand(1000.0) { Fortschritt("b", 0.0, null, false, 0L, 42.0) })
        assertEquals(StartStand.NichtLesbar, startStand(1000.0) { throw ApiFehler.NichtErreichbar })
        assertEquals(StartStand.NichtLesbar, startStand(1000.0) { throw ApiFehler.Server("500") })
        assertEquals(StartStand.NichtLesbar, startStand(1000.0) { throw IllegalStateException("kaputtes JSON") })
        // Abgelaufene Anmeldung geht weiter (ServerApi meldet ab).
        assertFailsWith<ApiFehler.AnmeldungAbgelaufen> { startStand(1000.0) { throw ApiFehler.AnmeldungAbgelaufen } }
    }

    @Test
    fun merktSekundenDesLetztenErfolgreichenSaves() = runTest {
        val f = HoerFortschritt(speichern = { f, _ -> gespeichert += f }, uhr = { jetzt }, scope = this, startSekunden = 40.0)
        assertEquals(40.0, f.zuletztGespeichertSek)
        jetzt += 6000
        f.position(50.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(50.0, f.zuletztGespeichertSek)
        // Übernommener fremder Stand zählt als bekannt.
        f.standUebernommen(800.0)
        assertEquals(800.0, f.zuletztGespeichertSek)
    }

    @Test
    fun fehlgeschlagenerSaveAendertMerkwertNicht() = runTest {
        val f = HoerFortschritt(speichern = { _, _ -> error("Netz weg") }, uhr = { jetzt }, scope = this, startSekunden = 40.0)
        jetzt += 6000
        f.position(500.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(40.0, f.zuletztGespeichertSek)
    }

    @Test
    fun fremderStandNachLangerPause() {
        fun server(sek: Double, aktualisiert: Long = 2_000L, fertig: Boolean = false) =
            Fortschritt("b", 0.0, null, fertig, aktualisiert, sek)
        // Kurz pausiert: nicht nachfragen.
        assertFalse(standPruefen(pausiertMs = 60_000L))
        assertTrue(standPruefen(pausiertMs = 60_001L))
        assertFalse(standPruefen(pausiertMs = null))
        // Echter fremder Stand (anderes Gerät, andere Sekunden): dorthin.
        assertEquals(800.0, fremdeSekunden(server(800.0), zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertEquals(294.0, fremdeSekunden(server(294.0), zuletztGespeichertSek = 400.0, lokal = 300.0))
        // Höchstens 5 s Abweichung vom Lokalen oder vom letzten Save: bleiben.
        assertNull(fremdeSekunden(server(305.0), zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertNull(fremdeSekunden(server(800.0), zuletztGespeichertSek = 798.0, lokal = 300.0))
        assertNull(fremdeSekunden(server(800.0), zuletztGespeichertSek = 300.0, lokal = 797.0))
        // Kein Stand, keine Sekunden oder anderswo fertig gehört: bleiben.
        assertNull(fremdeSekunden(null, zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertNull(fremdeSekunden(Fortschritt("b", 0.0, null, false, 2_000L, null), zuletztGespeichertSek = 300.0, lokal = 300.0))
        assertNull(fremdeSekunden(server(1000.0, fertig = true), zuletztGespeichertSek = 300.0, lokal = 300.0))
    }

    @Test
    fun serverUhrVorausSpringtNichtAufEigenenAeltherenStandZurueck() = runTest {
        // Offline weitergehört: Pause-Save schlug fehl, der Server hält den eigenen Stand von 300 s
        // mit einer Uhr, die vorausgeht («neuer»). Lokal steht es inzwischen bei 900 s.
        var klappt = false
        val f = HoerFortschritt(
            speichern = { f, _ -> if (klappt) gespeichert += f else error("offline") },
            uhr = { jetzt }, scope = this, startSekunden = 300.0,
        )
        jetzt += 6000
        f.position(900.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(300.0, f.zuletztGespeichertSek)
        val server = Fortschritt("b", 0.3, null, false, Long.MAX_VALUE, 300.0)
        assertNull(fremdeSekunden(server, f.zuletztGespeichertSek, lokal = 900.0))
        // Gegenprobe: anderes Gerät hat 300 s -> 600 s gehört, wir kennen nur 300.
        val fremd = Fortschritt("b", 0.6, null, false, 1L, 600.0)
        assertEquals(600.0, fremdeSekunden(fremd, f.zuletztGespeichertSek, lokal = 900.0))
    }

    @Test
    fun fehlgeschlagenesSpeichernWirdWiederholt() = runTest {
        var versuche = 0
        val f = HoerFortschritt(
            speichern = { f, _ -> versuche++; if (versuche == 1) error("Netz weg") else gespeichert += f },
            uhr = { jetzt },
            scope = this,
        )
        jetzt += 6000
        f.position(50.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        f.pause()
        runCurrent()
        assertEquals(listOf(50.0), gespeichert.map { it.sekunden })
    }

    @Test
    fun kapitelZurueckIstAusdruecklich() = runTest {
        val f = fortschritt()
        jetzt += 6000
        f.position(300.0, 1000.0, laeuft = true)
        f.sprung(600.0, 300.0)
        runCurrent()
        assertEquals(listOf(300.0), gespeichert.map { it.sekunden })
        assertEquals(listOf(true), ausdruecklich)
        // Der nächste reguläre Save ist wieder gewöhnlich.
        jetzt += 1000
        f.position(301.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(true, false), ausdruecklich)
        assertTrue(ausdruecklichZurueck(600.0, 300.0))
    }

    @Test
    fun minus30NichtAusdruecklich() = runTest {
        val f = fortschritt()
        jetzt += 6000
        f.position(570.0, 1000.0, laeuft = true)
        f.sprung(600.0, 570.0)
        runCurrent()
        assertEquals(listOf(false), ausdruecklich)
        assertFalse(ausdruecklichZurueck(600.0, 570.0))
        assertFalse(ausdruecklichZurueck(600.0, 569.0))
        assertTrue(ausdruecklichZurueck(600.0, 568.9))
        // Vorwärts nie.
        assertFalse(ausdruecklichZurueck(300.0, 600.0))
    }

    @Test
    fun ausdruecklichBleibtBisZumGelungenenSave() = runTest {
        var versuche = 0
        val f = HoerFortschritt(
            speichern = { s, a -> versuche++; if (versuche == 1) error("Server-Fehler"); gespeichert += s; ausdruecklich += a },
            uhr = { jetzt }, scope = this,
        )
        jetzt += 6000
        f.position(300.0, 1000.0, laeuft = false)
        f.sprung(600.0, 300.0)
        runCurrent()
        jetzt += 1000
        f.position(305.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(true), ausdruecklich)
    }

    @Test
    fun sprungInDerSchutzzeitGehtMitDemNaechstenSave() = runTest {
        val f = fortschritt()
        jetzt += 2000
        f.position(100.0, 1000.0, laeuft = true)
        f.sprung(700.0, 100.0)
        runCurrent()
        assertTrue(gespeichert.isEmpty())
        jetzt += 4000
        f.position(104.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(listOf(true), ausdruecklich)
    }

    /** Attrappe mit Sync-Verhalten: ein offener lokaler Stand wird beim Lesen nachgereicht und gewinnt. */
    private class SyncWeg(var server: Fortschritt?, var offen: FortschrittSetzen?) : FortschrittWeg {
        override suspend fun lesen(buchId: String): Fortschritt? {
            val o = offen
            val s = server
            if (o != null && (s == null || (o.sekunden ?: 0.0) > (s.sekunden ?: 0.0))) {
                server = Fortschritt(buchId, o.anteil, null, false, 9L, o.sekunden)
            }
            offen = null
            return server
        }

        override suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean) {
            offen = f
        }
    }

    @Test
    fun nachSyncKeinRuecksprungAufAltenServerStand() = runTest {
        // Offline bis 900 s gehört (lokal offen), der Server kennt noch 300 s. Vor ▶ liest der Dienst
        // über den Fortschritt-Weg: der gleicht zuerst ab und liefert 900 – kein Sprung zurück auf 300.
        val weg = SyncWeg(server = Fortschritt("b", 0.3, null, false, 1L, 300.0), offen = null)
        val f = HoerFortschritt(speichern = { s, a -> weg.schreiben("b", s, a) }, uhr = { jetzt }, scope = this, startSekunden = 300.0)
        jetzt += 6000
        f.position(900.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        assertEquals(900.0, weg.offen?.sekunden)
        val stand = weg.lesen("b")
        assertEquals(900.0, stand?.sekunden)
        assertNull(fremdeSekunden(stand, f.zuletztGespeichertSek, lokal = 900.0))
        // Gegenprobe: der direkte Server-Stand (ohne Abgleich) hätte auf 300 zurückgespult.
        assertEquals(300.0, fremdeSekunden(Fortschritt("b", 0.3, null, false, 1L, 300.0), zuletztGespeichertSek = 250.0, lokal = 900.0))
    }

    @Test
    fun uebernommenerFremderStandIstKeinAusdruecklicherSprung() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 500.0, sekunden = 20)
        gespeichert.clear(); ausdruecklich.clear()
        // Anderswo weiter hinten gehört: die Wiedergabe springt programmatisch auf 100 s zurück.
        f.standUebernommen(100.0)
        f.position(100.0, 1000.0, laeuft = true)
        f.sprung(520.0, 100.0)
        runCurrent()
        assertEquals(listOf(false), ausdruecklich)
    }

    @Test
    fun spaeterSprungNachUebernahmeBleibtAusdruecklich() = runTest {
        val f = fortschritt()
        abspielen(f, ab = 500.0, sekunden = 20)
        f.standUebernommen(100.0)
        runCurrent()
        gespeichert.clear(); ausdruecklich.clear()
        // Der Sprung des Nutzers kommt erst später (> 2 s) und nicht aufs übernommene Ziel.
        jetzt += 5000
        f.position(50.0, 1000.0, laeuft = true)
        f.sprung(300.0, 50.0)
        runCurrent()
        assertEquals(listOf(true), ausdruecklich)
    }

    @Test
    fun abwartenWartetAufLaufendesSpeichern() = runTest {
        val frei = kotlinx.coroutines.CompletableDeferred<Unit>()
        val fertig = mutableListOf<Double>()
        val f = HoerFortschritt(
            speichern = { s, _ -> frei.await(); fertig += s.sekunden!! },
            uhr = { jetzt },
            scope = this,
        )
        jetzt += 10_000
        f.position(42.0, 1000.0, laeuft = false)
        f.pause()
        runCurrent()
        var abgewartet = false
        val w = launch { f.abwarten(); abgewartet = true }
        runCurrent()
        assertFalse(abgewartet)
        frei.complete(Unit)
        runCurrent()
        assertTrue(abgewartet)
        assertEquals(listOf(42.0), fertig)
        w.join()
    }
}
