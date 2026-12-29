package app.liber.server.bibliothek.lesen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** `namenZerlegen` gegen ABS 2.38.0 `parseNameString.parse` (Werte mit Node aus der echten Quelle). */
class NamenTest {

    @Test
    fun wieAbs() {
        assertEquals(listOf("Jon Smith", "Jane Smith"), namenZerlegen("Jon Smith, Jane Smith"))
        assertEquals(listOf("Jon Smith", "Jane Smith"), namenZerlegen("Smith, Jon, Smith, Jane"))
        assertEquals(listOf("Milton Friedman", "Rose Friedman"), namenZerlegen("Friedman, Milton & Friedman, Rose"))
        assertEquals(listOf("Anna Muster", "Bert Beispiel"), namenZerlegen("Anna Muster and Bert Beispiel"))
        assertEquals(listOf("Muster", "Bert Beispiel"), namenZerlegen("Muster; Bert Beispiel"))
        assertEquals(listOf("Jon Smith"), namenZerlegen("Dr. Jon Smith Jr."))
        assertEquals(listOf("von Mises"), namenZerlegen("von Mises"))
        assertEquals(listOf("Ludwig von Mises"), namenZerlegen("Ludwig von Mises"))
        assertEquals(listOf("Anna Muster"), namenZerlegen("Muster, Anna"))
        assertEquals(listOf("Jon Smith"), namenZerlegen("Smith, Jon, Extra"))
        assertEquals(listOf("村上春樹", "柴田元幸"), namenZerlegen("村上春樹, 柴田元幸"))
        assertEquals(listOf("Jon Smith"), namenZerlegen("Jon Smith, Jon Smith"))
        assertEquals(emptyList(), namenZerlegen(""))
        assertEquals(emptyList(), namenZerlegen(null))
        assertEquals(listOf("A. B. Muster"), namenZerlegen("A. B. Muster"))
    }

    /** Gross-/Kleinschreibung korrigiert ABS nur, wenn der ganze Name klein oder gross ist. */
    @Test
    fun schreibungWieAbs() {
        assertEquals(listOf("Anna Muster"), namenZerlegen("anna muster"))
        assertEquals(listOf("von Mises"), namenZerlegen("VON MISES"))
        assertEquals(listOf("Anna / Bert"), namenZerlegen("Anna / Bert"))
    }

    /**
     * Nur lokal: mit `ABS_PARSE_NAME` (Pfad zu `parseNameString.js`) und `node` im PATH 200 Namen aus einem
     * festen Wortvorrat gegen das echte ABS. Ohne beides übersprungen, auch unter `LIBER_TESTS_STRENG`.
     */
    @Test
    fun orakelVergleich() {
        val js = System.getenv("ABS_PARSE_NAME")?.takeIf { it.isNotBlank() && File(it).isFile }
        assumeTrue("ABS_PARSE_NAME fehlt", js != null)
        assumeTrue("node fehlt", nodeVorhanden())

        val zufall = Random(20261229)
        val eingaben = List(200) { namenstext(zufall) }
        val skript = """
            const p = require(process.argv[1]);
            const ein = JSON.parse(require('fs').readFileSync(0, 'utf8'));
            process.stdout.write(JSON.stringify(ein.map((s) => (p.parse(s) || {}).names || [])));
        """.trimIndent()
        val prozess = ProcessBuilder("node", "-e", skript, js!!).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        prozess.outputStream.use { it.write(JsonArray(eingaben.map(::JsonPrimitive)).toString().toByteArray()) }
        val aus = prozess.inputStream.readBytes().decodeToString()
        check(prozess.waitFor(30, TimeUnit.SECONDS) && prozess.exitValue() == 0) { "node scheiterte" }
        val erwartet = Json.parseToJsonElement(aus).jsonArray.map { l -> l.jsonArray.map { it.jsonPrimitive.content } }
        eingaben.forEachIndexed { i, s -> assertEquals(erwartet[i], namenZerlegen(s), "Eingabe «$s»") }
    }

    private fun nodeVorhanden(): Boolean = try {
        val p = ProcessBuilder("node", "--version").redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    } catch (e: Exception) {
        false
    }

    /** Ein bis vier Namen aus Wörtern, Titeln, Präfixen, Suffixen, Spitznamen, verbunden mit ABS-Trennern. */
    private fun namenstext(z: Random): String {
        val anzahl = 1 + z.nextInt(4)
        val namen = List(anzahl) { name(z) }
        val trenner = TRENNER[z.nextInt(TRENNER.size)]
        return namen.joinToString(trenner).let { if (z.nextInt(10) == 0) "  $it " else it }
    }

    private fun name(z: Random): String {
        val teile = mutableListOf<String>()
        if (z.nextInt(6) == 0) teile += TITEL[z.nextInt(TITEL.size)]
        repeat(1 + z.nextInt(3)) {
            if (z.nextInt(5) == 0) teile += PRAEFIXE[z.nextInt(PRAEFIXE.size)]
            teile += WOERTER[z.nextInt(WOERTER.size)]
        }
        if (z.nextInt(8) == 0) teile.add(1.coerceAtMost(teile.size), SPITZNAMEN[z.nextInt(SPITZNAMEN.size)])
        if (z.nextInt(6) == 0) teile += SUFFIXE[z.nextInt(SUFFIXE.size)]
        var name = teile.joinToString(" ")
        when (z.nextInt(10)) {
            0 -> name = name.lowercase()
            1 -> name = name.uppercase()
            2 -> name = WOERTER[z.nextInt(WOERTER.size)] + ", " + name // «Nachname, Vorname»
        }
        return name
    }

    private companion object {
        val WOERTER = listOf(
            "Anna", "Bert", "Muster", "Beispiel", "Jon", "Jane", "Smith", "Mises", "A.", "B.", "McMuster",
            "Ölberg", "Zoë", "Ludwig", "Rose", "Milton", "Friedman", "Hans-Peter", "O'Muster", "E", "Y", "Und",
            "of", "the", "et", "村上春樹", "柴田元幸", "Mc", "Q.", "Lee",
        )
        val TITEL = listOf("Dr.", "Prof.", "Mr", "Frau", "Herr", "Sir", "Dr", "Mx")
        val PRAEFIXE = listOf("von", "van", "der", "de", "la", "du", "St.", "ibn", "l'")
        val SUFFIXE = listOf("Jr.", "Sr", "III", "PhD", "esq", "M.D.", "2", "Jr.,")
        val SPITZNAMEN = listOf("'Bobo'", "\"Kiki\"", "(Lulu)", "[Momo]", "“Nana”")
        val TRENNER = listOf(", ", " & ", " and ", "; ", ",", ";", " / ", "&", " und ")
    }
}
