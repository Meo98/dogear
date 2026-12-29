package app.liber.server.web

import app.liber.shared.Anfrage
import app.liber.shared.AnfrageStand
import app.liber.shared.AnfordernAnfrage
import app.liber.shared.Angebot
import app.liber.shared.AnmeldeAnfrage
import app.liber.shared.Art
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.ComicInhalt
import app.liber.shared.ComicSeite
import app.liber.shared.Faehigkeit
import app.liber.shared.FalscheVersion
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.Fund
import app.liber.shared.GenreAuswahl
import app.liber.shared.Geraet
import app.liber.shared.GenreWahl
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.IgnoriertInfo
import app.liber.shared.Kapitel
import app.liber.shared.KontoAendern
import app.liber.shared.KontoAnlegen
import app.liber.shared.KontoInfo
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import app.liber.shared.PasswortAendern
import app.liber.shared.PasswortSetzen
import app.liber.shared.Spur
import app.liber.shared.Suchergebnis
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.TrefferUebernehmen
import app.liber.shared.VerlaufEintrag
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsEintrag
import app.liber.shared.VerwaltungsRechte
import app.liber.shared.VorschlagReihe
import app.liber.shared.Vorschlaege
import app.liber.shared.WebIch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Vertrag zwischen Server und Web: je DTO ein Beispiel, so wie [LiberJson] es schreibt, liegt als
 * `web/test/vertrag/<Name>.json`. Das Web prüft dieselben Dateien gegen seine TypeScript-Typen
 * (`web/src/lib/api/vertrag.test.ts`). Ändert sich ein DTO, schlägt dieser Test fehl, bis die Dateien
 * mit `./gradlew :server:test --tests '*VertragTest*' -Pvertrag.schreiben` neu geschrieben sind –
 * danach zeigt der Web-Test, ob `modelle.ts` mitgezogen wurde.
 */
class VertragTest {

    private val kurz = BuchKurz(
        id = "li_vertrag-1",
        titel = "Die Verwandlung",
        autor = "Franz Kafka",
        reihe = null,
        format = BuchFormat.EPUB,
        hinzugefuegt = 1_766_000_000_000,
        fortschritt = 0.42,
        dauerSekunden = null,
    )

    private val hoerKurz = BuchKurz(
        id = "li_vertrag-2",
        titel = "Der Prozess",
        autor = null,
        reihe = "Kafka-Werke",
        format = BuchFormat.HOERBUCH,
        hinzugefuegt = 1_766_000_100_000,
        fortschritt = null,
        dauerSekunden = 3_600.5,
    )

    private val fund = Fund(
        quelleId = "hardcover:12345",
        titel = "Das Schloss",
        autoren = listOf("Franz Kafka"),
        coverUrl = "/api/quelle/cover?url=x",
        jahr = 1926,
        beschreibung = "Ein Landvermesser.",
        reihe = null,
        reihenNummer = 2.0,
    )

    /** Name = Dateiname ohne `.json` = Name des TypeScript-Typs in `modelle.ts`. */
    private val beispiele: List<Pair<String, JsonElement>> = listOf(
        eintrag("BuchKurz", kurz),
        eintrag("VerlaufEintrag", VerlaufEintrag(buch = hoerKurz, zuletzt = 1_766_000_200_000, fertigAm = null)),
        eintrag(
            "BuchDetail",
            BuchDetail(
                kurz = kurz,
                beschreibung = "Als Gregor Samsa eines Morgens erwachte …",
                seiten = null,
                dauerSekunden = null,
                dateiGroesse = 123_456,
                ausAnfrage = true,
            ),
        ),
        eintrag(
            "Fortschritt",
            Fortschritt(
                buchId = "li_vertrag-1",
                anteil = 0.42,
                locator = """{"href":"OEBPS/kapitel.xhtml","type":"application/xhtml+xml"}""",
                fertig = false,
                aktualisiert = 1_766_000_300_000,
                sekunden = null,
            ),
        ),
        eintrag(
            "FortschrittSetzen",
            FortschrittSetzen(anteil = 0.5, locator = null, fertig = null, sekunden = 1_800.0, dauer = 3_600.5),
        ),
        eintrag("AnmeldeAnfrage", AnmeldeAnfrage(benutzer = "leser", passwort = "geheim")),
        eintrag("WebIch", WebIch(benutzer = "leser")),
        eintrag(
            "ComicInhalt",
            ComicInhalt(buchId = "li_vertrag-3", seiten = listOf(ComicSeite(0, "001.jpg"), ComicSeite(1, "002.jpg"))),
        ),
        eintrag(
            "HoerbuchInhalt",
            HoerbuchInhalt(
                buchId = "li_vertrag-2",
                dauer = 3_600.5,
                kapitel = listOf(Kapitel(0, "Kapitel 1", 0.0, 1_800.0), Kapitel(1, "Kapitel 2", 1_800.0, 3_600.5)),
                spuren = listOf(Spur(0, 0.0, 3_600.5, "audio/mpeg")),
            ),
        ),
        eintrag("Fehler", Fehler(meldung = "Schon in deiner Bibliothek", buchId = "li_vertrag-1")),
        eintrag("Fund", fund),
        eintrag(
            "Angebot",
            Angebot(angebotId = "a1b2", format = "epub", groesse = 456_789, quelle = "Usenet", art = Art.BUCH, titel = "Das Schloss"),
        ),
        eintrag(
            "Anfrage",
            Anfrage(
                id = 7,
                quelleId = "hardcover:12345",
                titel = "Das Schloss",
                autoren = listOf("Franz Kafka"),
                art = Art.HOERBUCH,
                stand = AnfrageStand.FEHLGESCHLAGEN,
                fortschritt = null,
                meldung = "Download fehlgeschlagen",
                buchId = null,
                erstellt = 1_766_000_400_000,
                nochmalsMoeglich = true,
            ),
        ),
        eintrag(
            "FalscheVersion",
            FalscheVersion(quelleId = "hardcover:12345", art = Art.BUCH, titel = "Das Schloss", autoren = listOf("Franz Kafka")),
        ),
        eintrag("Suchergebnis", Suchergebnis(bibliothek = listOf(kurz), quellen = listOf(fund), quellenHinweis = null)),
        eintrag(
            "AnfordernAnfrage",
            AnfordernAnfrage(quelleId = "hardcover:12345", art = Art.BUCH, angebotId = null, trotzdem = false, warnungOk = true),
        ),
        eintrag(
            "Vorschlaege",
            Vorschlaege(
                reihen = listOf(VorschlagReihe("Für dich", null, listOf(fund)), VorschlagReihe("Krimi", "krimi", emptyList())),
                erstellt = 1_766_000_500_000,
                hinweis = null,
            ),
        ),
        eintrag("GenreWahl", GenreWahl(schluessel = "krimi", name = "Krimi", gewaehlt = true, ausLesen = false)),
        eintrag("GenreAuswahl", GenreAuswahl(listOf("krimi", "fantasy"))),
        eintrag(
            "VerwaltungsRechte",
            VerwaltungsRechte(
                admin = true, aendern = true, loeschen = false, hochladen = true, coverImBuchordner = false, absWebUrl = null,
                faehigkeiten = listOf(Faehigkeit.KONTO, Faehigkeit.KONTEN),
            ),
        ),
        eintrag(
            "VerwaltungUebersicht",
            VerwaltungUebersicht(
                fehlend = listOf(VerwaltungsEintrag(buch = kurz, pfad = "Kafka/Die Verwandlung", fehlt = true, ungueltig = false)),
                doppelt = listOf(
                    listOf(
                        VerwaltungsEintrag(buch = kurz, pfad = "Kafka/Die Verwandlung", fehlt = false, ungueltig = false),
                        VerwaltungsEintrag(buch = hoerKurz, pfad = "Kafka/Die Verwandlung (2)", fehlt = false, ungueltig = true),
                    ),
                ),
                dateinamenTitel = emptyList(),
            ),
        ),
        eintrag(
            "MetadatenStand",
            MetadatenStand(
                buchId = "li_vertrag-1",
                titel = "Die Verwandlung",
                autoren = listOf("Franz Kafka"),
                reihe = "Kafka-Werke",
                reihenNummer = "1",
                beschreibung = null,
                stand = 1_766_000_600_000,
            ),
        ),
        eintrag(
            "MetadatenAendern",
            MetadatenAendern(
                titel = "Die Verwandlung",
                autoren = listOf("Franz Kafka", "Max Brod"),
                reihe = null,
                reihenNummer = null,
                beschreibung = "Als Gregor Samsa …",
                stand = 1_766_000_600_000,
            ),
        ),
        eintrag(
            "Treffer",
            Treffer(
                trefferId = "t1",
                anbieter = "audible.de",
                titel = "Der Prozess",
                untertitel = null,
                autoren = "Franz Kafka",
                jahr = "1925",
                reihe = "Kafka-Werke",
                reihenNummer = "2",
                beschreibung = null,
                hatCover = true,
            ),
        ),
        eintrag(
            "TrefferUebernehmen",
            TrefferUebernehmen(trefferId = "t1", felder = listOf(TrefferFeld.TITEL, TrefferFeld.COVER), stand = 1_766_000_600_000),
        ),
        eintrag("PasswortAendern", PasswortAendern(alt = "geheim-leser1", neu = "neu-geheim-leser1")),
        eintrag(
            "Geraet",
            Geraet(id = "0123456789abcdef", name = "Testgeraet/1.0", erstellt = 1_766_000_700_000, zuletztGenutzt = null, diesesGeraet = true),
        ),
        eintrag(
            "KontoInfo",
            KontoInfo(
                id = "konto-vertrag-1",
                name = "leser1",
                admin = false,
                aendern = true,
                loeschen = false,
                hochladen = true,
                aktiv = true,
                erstellt = 1_766_000_700_000,
                zuletztGesehen = 1_766_000_800_000,
            ),
        ),
        eintrag(
            "KontoAnlegen",
            KontoAnlegen(name = "leser2", passwort = "geheim-leser2", admin = false, aendern = false, loeschen = false, hochladen = true),
        ),
        eintrag("KontoAendern", KontoAendern(admin = false, aendern = true, loeschen = true, hochladen = false, aktiv = false)),
        eintrag("PasswortSetzen", PasswortSetzen(neu = "neu-geheim-leser2")),
        eintrag(
            "IgnoriertInfo",
            IgnoriertInfo(id = 3, pfad = "Kafka/Die Verwandlung", art = "buch", titel = "Die Verwandlung", grund = "doppelt", seit = 1_766_000_900_000),
        ),
    )

    @Test
    fun alleDtosWieImWeb() {
        val ordner = File(System.getProperty("liber.vertragOrdner") ?: fail("liber.vertragOrdner fehlt (Gradle setzt es)"))
        if (System.getProperty("liber.vertragSchreiben") == "true") {
            ordner.mkdirs()
            ordner.listFiles { f -> f.name.endsWith(".json") }?.forEach { it.delete() }
            for ((name, json) in beispiele) File(ordner, "$name.json").writeText(SCHOEN.encodeToString(JsonElement.serializer(), json) + "\n")
            return
        }
        for ((name, erwartet) in beispiele) {
            val datei = File(ordner, "$name.json")
            assertTrue(datei.isFile, "$datei fehlt – mit -Pvertrag.schreiben erzeugen")
            val imWeb = LiberJson.parseToJsonElement(datei.readText())
            assertEquals(erwartet, imWeb, "$name.json weicht vom Server-DTO ab – mit -Pvertrag.schreiben neu schreiben und modelle.ts nachziehen")
        }
        val bekannt = beispiele.map { "${it.first}.json" }.toSet()
        val fremd = ordner.listFiles { f -> f.name.endsWith(".json") }.orEmpty().map { it.name }.filter { it !in bekannt }
        assertEquals(emptyList(), fremd, "Vertragsdateien ohne DTO-Beispiel")
    }

    private inline fun <reified T> eintrag(name: String, wert: T): Pair<String, JsonElement> =
        name to LiberJson.encodeToJsonElement(serializer<T>(), wert)

    private companion object {
        /** Nur für lesbare Dateien; der Inhalt stammt aus [LiberJson]. */
        val SCHOEN = Json { prettyPrint = true }
    }
}
