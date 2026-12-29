package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.scan.DateiArt
import app.liber.server.bibliothek.scan.GefundeneDatei
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HoerbuchaufbauTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResource("/ffprobe/$name")) { "Fixture $name fehlt" }.readText()

    private fun datei(relPfad: String, mtime: Long = 0) =
        GefundeneDatei(relPfad, Path.of("/nirgends", relPfad), DateiArt.AUDIO, 1000, mtime, 1, relPfad.hashCode().toLong())

    private fun probe(
        dauer: Double = 10.0,
        track: Int? = null,
        disc: Int? = null,
        tags: Map<String, String> = emptyMap(),
        kapitel: List<ProbeKapitel> = emptyList(),
    ) = AudioProbe(dauer, tags, kapitel, false, track, disc)

    private fun reihenfolge(vararg p: Pair<GefundeneDatei, AudioProbe>) =
        hoerbuchBauen(p.toList()).spuren.map { it.datei }

    @Test
    fun fixtureM4bMitKapiteln() {
        val p = probeAusJson(fixture("m4b-kapitel.json"))
        assertEquals(3600.5, p.dauer)
        assertEquals(3, p.kapitel.size)
        assertEquals(ProbeKapitel(1200.0, 2400.0, "Zweites Kapitel"), p.kapitel[1])
        assertTrue(p.hatBild)
        assertEquals(1, p.track)
        assertEquals(null, p.disc)
    }

    @Test
    fun fixtureMp3TagsKleinUndTrackDisc() {
        val p = probeAusJson(fixture("mp3-track.json"))
        assertEquals(95.25, p.dauer)
        assertEquals("Der Leuchtturm", p.tags["album"])
        assertEquals("Teil sieben", p.tags["title"])
        assertEquals("Emil Stimme", p.tags["narrator"])
        assertTrue("empty" !in p.tags)
        assertEquals(7, p.track)
        assertEquals(2, p.disc)
        assertEquals(false, p.hatBild)
        assertEquals(emptyList(), p.kapitel)
    }

    @Test
    fun fixtureOhneTags() {
        val p = probeAusJson(fixture("ohne-tags.json"))
        assertEquals(12.0, p.dauer)
        assertEquals(emptyMap(), p.tags)
        assertEquals(null, p.track)
        val aufbau = hoerbuchBauen(listOf(datei("aufnahme.flac") to p))
        assertEquals(Metadaten(), aufbau.meta)
        assertEquals("audio/flac", aufbau.spuren.single().mime)
    }

    @Test
    fun kaputteOderLeereProbeIstUngueltig() {
        assertFailsWith<UngueltigeDatei> { probeAusJson("kein json") }
        assertFailsWith<UngueltigeDatei> { probeAusJson("{}") }
        // Nur ein Bild-Stream, keine Audiospur.
        assertFailsWith<UngueltigeDatei> {
            probeAusJson("""{"streams":[{"codec_type":"video"}],"format":{"duration":"5.0"}}""")
        }
        assertFailsWith<UngueltigeDatei> {
            probeAusJson("""{"streams":[{"codec_type":"audio"}],"format":{"duration":"0.000000"}}""")
        }
        assertFailsWith<UngueltigeDatei> {
            probeAusJson("""{"streams":[{"codec_type":"audio"}],"format":{}}""")
        }
    }

    @Test
    fun trackTagVorDateiname() {
        val folge = reihenfolge(
            datei("a.mp3") to probe(track = 3),
            datei("b.mp3") to probe(track = 1),
            datei("c.mp3") to probe(track = 2),
        )
        assertEquals(listOf("b.mp3", "c.mp3", "a.mp3"), folge)
    }

    @Test
    fun natuerlicheSortierungOhneTags() {
        // mtime ist absichtlich umgekehrt: sie darf nie zählen.
        val folge = reihenfolge(
            datei("10.mp3", mtime = 1) to probe(),
            datei("2.mp3", mtime = 3) to probe(),
            datei("1.mp3", mtime = 2) to probe(),
        )
        assertEquals(listOf("1.mp3", "2.mp3", "10.mp3"), folge)
    }

    @Test
    fun unvollstaendigeOderDoppelteTracksFallenAufDenPfadZurueck() {
        // Nur zwei von drei Dateien mit Track-Tag.
        assertEquals(
            listOf("1.mp3", "2.mp3", "3.mp3"),
            reihenfolge(datei("3.mp3") to probe(track = 1), datei("1.mp3") to probe(), datei("2.mp3") to probe(track = 2)),
        )
        // Alle mit Track 1 (schlecht getaggt): Pfad entscheidet.
        assertEquals(
            listOf("01 a.mp3", "02 b.mp3", "03 c.mp3"),
            reihenfolge(datei("03 c.mp3") to probe(track = 1), datei("01 a.mp3") to probe(track = 1), datei("02 b.mp3") to probe(track = 1)),
        )
    }

    @Test
    fun discVorTrack() {
        val folge = reihenfolge(
            datei("x1.mp3") to probe(disc = 2, track = 1),
            datei("x2.mp3") to probe(disc = 1, track = 2),
            datei("x3.mp3") to probe(disc = 1, track = 1),
            datei("x4.mp3") to probe(disc = 2, track = 2),
        )
        assertEquals(listOf("x3.mp3", "x2.mp3", "x1.mp3", "x4.mp3"), folge)
    }

    @Test
    fun discOrdnerOhneTagsNatuerlich() {
        val folge = reihenfolge(
            datei("CD2/01.mp3") to probe(),
            datei("CD10/01.mp3") to probe(),
            datei("CD1/02.mp3") to probe(),
            datei("CD1/01.mp3") to probe(),
        )
        assertEquals(listOf("CD1/01.mp3", "CD1/02.mp3", "CD2/01.mp3", "CD10/01.mp3"), folge)
    }

    @Test
    fun kapitelEinerDatei() {
        val p = probeAusJson(fixture("m4b-kapitel.json"))
        val aufbau = hoerbuchBauen(listOf(datei("buch.m4b") to p))
        assertEquals(
            listOf(
                KapitelZeile(0, 0.0, 1200.0, "Erstes Kapitel"),
                KapitelZeile(1, 1200.0, 2400.0, "Zweites Kapitel"),
                KapitelZeile(2, 2400.0, 3600.5, "Drittes Kapitel"),
            ),
            aufbau.kapitel,
        )
        assertEquals("audio/mp4", aufbau.spuren.single().mime)
    }

    @Test
    fun kapitelMehrererDateienMitOffset() {
        val aufbau = hoerbuchBauen(
            listOf(
                datei("2.mp3") to probe(dauer = 20.0, kapitel = listOf(ProbeKapitel(0.0, 5.0, "C"), ProbeKapitel(5.0, 20.0, "D"))),
                datei("1.mp3") to probe(
                    dauer = 10.0,
                    kapitel = listOf(ProbeKapitel(0.0, 4.0, "A"), ProbeKapitel(4.0, 10.0, "B"), ProbeKapitel(10.0, 10.05, "Rest")),
                ),
            ),
        )
        assertEquals(
            listOf(
                KapitelZeile(0, 0.0, 4.0, "A"),
                KapitelZeile(1, 4.0, 10.0, "B"),
                KapitelZeile(2, 10.0, 15.0, "C"),
                KapitelZeile(3, 15.0, 30.0, "D"),
            ),
            aufbau.kapitel,
        )
    }

    @Test
    fun ohneKapitelKeineKapitelZeilen() {
        // Keine Datei mit Kapiteln.
        assertEquals(emptyList(), hoerbuchBauen(listOf(datei("1.mp3") to probe(), datei("2.mp3") to probe())).kapitel)
        // Nur eine von zwei Dateien mit Kapiteln: nach Ruling 9 auch nichts.
        val gemischt = hoerbuchBauen(
            listOf(datei("1.mp3") to probe(kapitel = listOf(ProbeKapitel(0.0, 10.0, "A"))), datei("2.mp3") to probe()),
        )
        assertEquals(emptyList(), gemischt.kapitel)
        assertEquals(emptyList(), hoerbuchBauen(listOf(datei("1.mp3") to probe())).kapitel)
    }

    @Test
    fun albumVorTitel() {
        val p = probeAusJson(fixture("m4b-kapitel.json"))
        val meta = hoerbuchBauen(listOf(datei("buch.m4b") to p)).meta
        assertEquals("Die Gezeitenuhr", meta.titel)
        // artist vor album_artist wie ABS bei Büchern.
        assertEquals(listOf("Ada Beispiel"), meta.autoren)
        assertEquals(listOf("Nora Sprecherin"), meta.sprecher)
        assertEquals("<p>Eine erfundene Geschichte.</p>", meta.beschreibungHtml)
        assertEquals("2019", meta.jahr)
        assertEquals(listOf("Abenteuer", "Jugendbuch"), meta.genres)
        // Ohne album gilt title.
        assertEquals("Nur Titel", metaAusTags(mapOf("title" to "Nur Titel")).titel)
    }

    @Test
    fun mp3TagsAusFixture() {
        val meta = hoerbuchBauen(listOf(datei("07 - Teil.mp3") to probeAusJson(fixture("mp3-track.json")))).meta
        assertEquals("Der Leuchtturm", meta.titel)
        assertEquals(listOf("Carla Muster", "Dora Probe"), meta.autoren)
        assertEquals(listOf("Emil Stimme"), meta.sprecher)
        assertEquals(listOf(Reihe("Küstenreihe", "4")), meta.reihen)
        assertEquals("de", meta.sprache)
        assertEquals("2021", meta.jahr)
        assertEquals(listOf("Krimi"), meta.genres)
    }

    @Test
    fun reiheAusMvnm() {
        val meta = hoerbuchBauen(listOf(datei("buch.m4b") to probeAusJson(fixture("m4b-kapitel.json")))).meta
        assertEquals(listOf(Reihe("Uhrwerk-Reihe", "2")), meta.reihen)
        // series schlägt mvnm, der Teil kommt aus mvin (wie ABS), grouping kommt zuletzt.
        assertEquals(
            listOf(Reihe("Eigen", "3")),
            metaAusTags(mapOf("series" to "Eigen", "mvnm" to "Andere", "mvin" to "3")).reihen,
        )
        assertEquals(
            listOf(Reihe("Erste Reihe", "1"), Reihe("Zweite", "2.5"), Reihe("Ohne Nummer", null)),
            metaAusTags(mapOf("grouping" to "Erste Reihe #1; Zweite #2.5; Ohne Nummer")).reihen,
        )
    }

    @Test
    fun autorAusArtistVorAlbumArtist() {
        // Abnahme-Befund: album_artist enthält oft den Sprecher (hier mit Leerzeichen am Ende).
        val meta = metaAusTags(mapOf("artist" to "Autor Eins", "album_artist" to "Sprecher Zwei "))
        assertEquals(listOf("Autor Eins"), meta.autoren)
        // Nur album_artist gesetzt: wird Autor, getrimmt.
        assertEquals(listOf("Sprecher Zwei"), metaAusTags(mapOf("album_artist" to " Sprecher Zwei ")).autoren)
        assertEquals(listOf("Autor Drei"), metaAusTags(mapOf("tpe2" to "Autor Drei")).autoren)
    }

    @Test
    fun reiheWieAbs() {
        // Teil aus jedem Teil-Tag, auch wenn der Name aus einem anderen Tag kommt (ABS tryGrabTags).
        assertEquals(listOf(Reihe("Eigen", "3")), metaAusTags(mapOf("series" to "Eigen", "mvin" to "3")).reihen)
        assertEquals(listOf(Reihe("Schau", "5")), metaAusTags(mapOf("show" to "Schau", "episode_id" to "5")).reihen)
        assertEquals(listOf(Reihe("Satz", "2")), metaAusTags(mapOf("mvnm" to "Satz", "part" to "2")).reihen)
        // Mehrere Reihen in series/series-part, gleich viele Teile.
        assertEquals(
            listOf(Reihe("Erste", "1"), Reihe("Zweite", "4")),
            metaAusTags(mapOf("series" to "Erste; Zweite", "series-part" to "1; 4")).reihen,
        )
        // Ungleich viele: alles als ein Name, wie ABS.
        assertEquals(
            listOf(Reihe("Erste; Zweite", "1;")),
            metaAusTags(mapOf("series" to "Erste; Zweite", "series-part" to "1;")).reihen,
        )
    }

    @Test
    fun sprecherNarratorVorComposerUndAutorTrenner() {
        val meta = metaAusTags(mapOf("artist" to "A Eins/B Zwei & C Drei; A Eins", "composer" to "K", "comment" to "Kommentar"))
        // Wie ABS `parseNameString` (E26): mit `&` gilt nur `&` (und `,`), `/` und `;` trennen dann nicht.
        assertEquals(listOf("A Eins/B Zwei", "C Drei; A Eins"), meta.autoren)
        assertEquals(listOf("K"), meta.sprecher)
        assertEquals("Kommentar", meta.beschreibungHtml)
    }

    @Test
    fun metadatenVonDerErstenSpur() {
        val aufbau = hoerbuchBauen(
            listOf(
                datei("2.mp3") to probe(tags = mapOf("album" to "Falsch")),
                datei("1.mp3") to probe(tags = mapOf("album" to "Richtig")),
            ),
        )
        assertEquals("Richtig", aufbau.meta.titel)
    }

    @Test
    fun startIstSummeDerDauern() {
        val aufbau = hoerbuchBauen(
            listOf(
                datei("c.mp3") to probe(dauer = 3.25),
                datei("a.mp3") to probe(dauer = 1.5),
                datei("b.mp3") to probe(dauer = 2.0),
            ),
        )
        assertEquals(listOf(0, 1, 2), aufbau.spuren.map { it.idx })
        assertEquals(listOf(0.0, 1.5, 3.5), aufbau.spuren.map { it.start })
        assertEquals(listOf(1.5, 2.0, 3.25), aufbau.spuren.map { it.dauer })
        assertEquals(6.75, aufbau.dauer)
        assertEquals("audio/mpeg", aufbau.spuren[0].mime)
    }

    @Test
    fun mimeNachEndung() {
        val erwartet = mapOf(
            "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "M4B" to "audio/mp4", "mp4" to "audio/mp4",
            "aac" to "audio/aac", "flac" to "audio/flac", "ogg" to "audio/ogg", "oga" to "audio/ogg",
            "opus" to "audio/ogg", "wav" to "audio/wav", "webm" to "audio/webm", "mka" to "audio/x-matroska",
            "wma" to "audio/x-ms-wma", "aiff" to "audio/aiff",
        )
        for ((endung, mime) in erwartet) assertEquals(mime, audioMime(endung), endung)
    }

    // ---------- Fix-Welle: Kapitel einer Datei filtern und klemmen, Ersatztitel ----------

    @Test
    fun kapitelEinerDateiGefiltertUndAufDauerGeklemmt() {
        val aufbau = hoerbuchBauen(
            listOf(
                datei("buch.m4b") to probe(
                    dauer = 100.0,
                    kapitel = listOf(
                        ProbeKapitel(0.0, 40.0, "A"),
                        ProbeKapitel(40.0, 40.05, "Winzig"),
                        ProbeKapitel(40.0, 130.0, "B"),
                        ProbeKapitel(150.0, 160.0, "Jenseits"),
                    ),
                ),
            ),
        )
        // Zu kurz und hinter dem Ende fallen weg; das Ende wird auf die Dauer geklemmt; idx lückenlos.
        assertEquals(listOf(KapitelZeile(0, 0.0, 40.0, "A"), KapitelZeile(1, 40.0, 100.0, "B")), aufbau.kapitel)
    }

    @Test
    fun kapitelMehrererDateienAufTeildauerGeklemmt() {
        val aufbau = hoerbuchBauen(
            listOf(
                datei("1.mp3") to probe(dauer = 10.0, kapitel = listOf(ProbeKapitel(0.0, 12.0, "A"))),
                datei("2.mp3") to probe(dauer = 5.0, kapitel = listOf(ProbeKapitel(0.0, 5.0, "B"))),
            ),
        )
        // Ein Kapitel, das über sein Dateiende hinaus reicht, überlappt nie das nächste.
        assertEquals(listOf(KapitelZeile(0, 0.0, 10.0, "A"), KapitelZeile(1, 10.0, 15.0, "B")), aufbau.kapitel)
    }

    @Test
    fun ersatztitelZaehltNurAusgegebeneKapitel() {
        val json = """{"streams":[{"codec_type":"audio"}],"format":{"duration":"30.0"},"chapters":[""" +
            """{"start_time":"x","end_time":"5.0"},""" +
            """{"start_time":"0.0","end_time":"10.0"},""" +
            """{"start_time":"10.0","end_time":"30.0","tags":{"title":"Schluss"}}]}"""
        val p = probeAusJson(json)
        assertEquals(listOf(ProbeKapitel(0.0, 10.0, "Kapitel 1"), ProbeKapitel(10.0, 30.0, "Schluss")), p.kapitel)
    }
}
