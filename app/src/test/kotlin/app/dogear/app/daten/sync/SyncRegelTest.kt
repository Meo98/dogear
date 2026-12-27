package app.dogear.app.daten.sync

import app.dogear.app.daten.lokal.LokalerStand
import app.dogear.shared.DogearJson
import app.dogear.shared.Fortschritt
import app.dogear.shared.FortschrittSetzen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncRegelTest {
    private fun server(anteil: Double, aktualisiert: Long = 1000, fertig: Boolean = false, sekunden: Double? = null) =
        Fortschritt("b1", anteil, null, fertig, aktualisiert, sekunden)

    private fun zeile(f: FortschrittSetzen, ausdruecklichSeit: Long? = null, offen: Boolean = true) = LokalerStand(
        konto = "k", buchId = "b1", fortschritt = DogearJson.encodeToString(FortschrittSetzen.serializer(), f),
        zeit = 1500, offen = offen, vergleichen = true, ausdruecklichSeit = ausdruecklichSeit,
    )

    @Test
    fun ohneServerStandSenden() {
        assertEquals(SyncEntscheid.Senden, syncEntscheid(zeile(FortschrittSetzen(0.1, null)), null))
    }

    @Test
    fun weiterSenden() {
        assertTrue(istWeiter(FortschrittSetzen(0.5, null), server(0.4)))
        assertEquals(SyncEntscheid.Senden, syncEntscheid(zeile(FortschrittSetzen(0.5, null)), server(0.4)))
    }

    @Test
    fun gleichNichtSenden() {
        val s = server(0.4)
        assertFalse(istWeiter(FortschrittSetzen(0.40005, null), s))
        assertEquals(SyncEntscheid.Verwerfen(s), syncEntscheid(zeile(FortschrittSetzen(0.40005, null)), s))
    }

    @Test
    fun hoerbuchVergleichtSekunden() {
        // Anteil lokal kleiner, aber Sekunden zählen.
        val lokal = FortschrittSetzen(0.0, null, sekunden = 120.0, dauer = 1000.0)
        assertTrue(istWeiter(lokal, server(0.5, sekunden = 100.0)))
        assertEquals(SyncEntscheid.Senden, syncEntscheid(zeile(lokal), server(0.5, sekunden = 100.0)))
        // Weniger als eine Sekunde weiter gilt als gleich.
        assertFalse(istWeiter(FortschrittSetzen(0.0, null, sekunden = 100.5), server(0.0, sekunden = 100.0)))
        // Server ohne Sekunden zählt als 0.
        assertTrue(istWeiter(FortschrittSetzen(0.0, null, sekunden = 5.0), server(0.9)))
    }

    @Test
    fun serverFertigGewinnt() {
        val s = server(0.2, fertig = true)
        assertFalse(istWeiter(FortschrittSetzen(0.9, null), s))
        assertEquals(SyncEntscheid.Verwerfen(s), syncEntscheid(zeile(FortschrittSetzen(0.9, null)), s))
    }

    @Test
    fun lokalFertigGewinnt() {
        assertTrue(istWeiter(FortschrittSetzen(0.1, null, fertig = true), server(0.9)))
    }

    @Test
    fun ausdruecklichNeuerGewinnt() {
        val z = zeile(FortschrittSetzen(0.1, null), ausdruecklichSeit = 2000)
        assertEquals(SyncEntscheid.Senden, syncEntscheid(z, server(0.8, aktualisiert = 1000)))
    }

    @Test
    fun ausdruecklichAelterVerliert() {
        val s = server(0.8, aktualisiert = 1000)
        val z = zeile(FortschrittSetzen(0.1, null), ausdruecklichSeit = 500)
        assertEquals(SyncEntscheid.Verwerfen(s), syncEntscheid(z, s))
    }

    @Test
    fun vonVornDannWeiterlesenBleibtAusdruecklich() {
        val vonVorn = zusammenfuehren(
            alt = null, konto = "k", buchId = "b1", neu = FortschrittSetzen(0.0, null, vonVorn = true),
            ausdruecklich = true, zeit = 2000, offen = true,
        )
        assertEquals(2000L, vonVorn.ausdruecklichSeit)
        val weiter = zusammenfuehren(
            alt = vonVorn, konto = "k", buchId = "b1", neu = FortschrittSetzen(0.05, null),
            ausdruecklich = false, zeit = 3000, offen = true,
        )
        assertEquals(2000L, weiter.ausdruecklichSeit)
        assertEquals(3000L, weiter.zeit)
        assertTrue(weiter.offen && weiter.vergleichen)
        // Beim Nachreichen gewinnt der neue Anfang gegen einen älteren Server-Stand.
        assertEquals(SyncEntscheid.Senden, syncEntscheid(weiter, server(0.8, aktualisiert = 1000)))
    }

    @Test
    fun ausdruecklichVerfaelltNachGeschlossenerZeile() {
        val alt = zeile(FortschrittSetzen(0.0, null), ausdruecklichSeit = 2000, offen = false)
        val neu = zusammenfuehren(alt, "k", "b1", FortschrittSetzen(0.1, null), false, 3000, offen = true)
        assertEquals(null, neu.ausdruecklichSeit)
    }
}
