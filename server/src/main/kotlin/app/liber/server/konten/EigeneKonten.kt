package app.liber.server.konten

import app.liber.server.backend.AnmeldungAbgelehnt
import app.liber.server.backend.Herkunft
import app.liber.server.backend.KeinZugriff
import app.liber.server.backend.Konten
import app.liber.server.backend.NichtAngemeldet
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.UngueltigeEingabe
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Ich
import app.liber.server.verwaltung.KEINE_BERECHTIGUNG
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Geraet
import app.liber.shared.KontoAendern
import app.liber.shared.KontoAnlegen
import app.liber.shared.KontoInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

private val log = LoggerFactory.getLogger("app.liber.server.konten.EigeneKonten")

/** Präfix, das ein Bearer nie tragen darf: so heissen Verweise einer Web-Sitzung (Entscheid 3). */
const val TOKEN_VERWEIS = "verweis:"

internal const val ALTES_PASSWORT_FALSCH = "Altes Passwort falsch"

/** Länge der Geräte-ID: so viele Hex-Zeichen vom Anfang des Token-Hashes. */
private const val GERAET_ID_LAENGE = 16

private val GERAET_ID_FORM = Regex("^[0-9a-f]{$GERAET_ID_LAENGE}$")

/** Höchstlänge eines Namens bei der Anmeldung (wie [nameFehler]); länger wird ohne Hashen abgelehnt. */
private const val MAX_NAME = 64

/** Gerätenamen werden auf so viele Zeichen gekürzt. */
private const val MAX_GERAET = 80

private const val GERAET_UNBEKANNT = "Unbekanntes Gerät"

/** Form eines echten Tokens: 32 Byte base64url ohne Padding. */
private val TOKEN_FORM = Regex("^[A-Za-z0-9_-]{43}$")

/** Form eines Token-Hashes (sha256 als kleines Hex). */
private val HASH_FORM = Regex("^[0-9a-f]{64}$")

internal fun sha256Hex(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** Hash des Tokens dieses Aufrufers: der Verweis einer Web-Sitzung oder sha256-Hex des Bearer-Tokens. */
fun Aufrufer.tokenHash(): String = verweis ?: sha256Hex(token)

/** Token-Hash zu einem [Aufrufer.schluessel] (`v:<hash>` oder roher Token). */
fun schluesselHash(schluessel: String): String =
    if (schluessel.startsWith("v:")) schluessel.removePrefix("v:") else sha256Hex(schluessel)

/** Neuer Token: 32 Byte aus [zufall], base64url ohne Padding (43 Zeichen, Entscheid 2). */
internal fun neuesToken(zufall: SecureRandom): String {
    val bytes = ByteArray(32)
    zufall.nextBytes(bytes)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/** Gerätename aus dem User-Agent: ohne Steuerzeichen, getrimmt, höchstens [MAX_GERAET] Zeichen, sonst «Unbekanntes Gerät». */
internal fun geraetName(roh: String?): String =
    roh.orEmpty().filterNot { Character.isISOControl(it) }.trim().take(MAX_GERAET).trim().ifEmpty { GERAET_UNBEKANNT }

/** Konto des internen Aufrufers ([Aufrufer.system]); steht nie in der Datenbank. */
private val SYSTEM_KONTO = Konto(
    id = "system",
    name = "system",
    typ = KontoTyp.ADMIN,
    darfAendern = true,
    darfLoeschen = true,
    darfHochladen = true,
    aktiv = true,
    erstellt = 0,
    zuletztGesehen = null,
)

/**
 * Libers eigene Konten (`LIBER_KONTEN=eigen`): Anmeldung gegen `benutzer`, Tokens als sha256-Hex in `token`.
 *
 * Hält den einzigen Konto-Cache (Token-Hash → Konto, [cacheMs], Entscheid 8). Wer Tokens entfernt, ein Konto
 * sperrt, löscht oder ihm ein neues Passwort gibt, ruft danach [widerrufen] mit den entfernten Hashes (leert den
 * Cache und meldet sie den Hörern aus [beimWiderruf]); wer nur Rechte ändert, ruft [kontoVergessen].
 *
 * Passwortprüfungen laufen auf `Dispatchers.Default`, höchstens zwei gleichzeitig (Entscheid 5), nie unter der
 * Datenbanksperre; Datenbankzugriffe auf `Dispatchers.IO`.
 */
class EigeneKonten(
    private val db: KontenDb,
    private val bremse: Anmeldebremse,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val zufall: SecureRandom = SecureRandom(),
    private val cacheMs: Long = 60_000L,
    private val passwoerter: Passwoerter = Passwoerter.Standard,
    /** Nur für Tests: läuft vor jeder Datenbankabfrage nach einem Token-Hash. */
    private val beiTokenAbfrage: () -> Unit = {},
) : Konten {

    private class Eintrag(val konto: Konto, val bis: Long)

    private val cache = ConcurrentHashMap<String, Eintrag>()

    /** Wächst bei jedem Widerruf; ein Abfrageergebnis von davor kommt nicht mehr in den Cache. */
    private val stand = AtomicLong()

    private val hoerer = CopyOnWriteArrayList<(Set<String>) -> Unit>()

    private val rechnen = Semaphore(2)

    init {
        // Der Argon2id-Dummy entsteht beim Start, nicht bei der ersten Anmeldung (sonst wäre sie messbar langsamer).
        Passwoerter.Standard.hashCode()
    }

    override val eigeneTokens: Boolean get() = true

    override suspend fun anmelden(benutzer: String, passwort: String, herkunft: Herkunft): AnmeldeAntwort {
        // Schutz vor Rechenlast: offensichtlich unbrauchbare Eingaben kosten weder Hash noch Bremsplatz.
        if (nameKlein(benutzer).length > MAX_NAME || passwort.length > Passwoerter.MAX_PASSWORT) throw AnmeldungAbgelehnt()
        val versuch = bremse.versuchen(benutzer, herkunft.ip)
        var gelungen = false
        try {
            val treffer = withContext(Dispatchers.IO) { db.nachName(benutzer) }
            val passt = passwortRechnen {
                if (treffer == null) {
                    passwoerter.dummyPruefen(passwort)
                } else {
                    // Auch ein inaktives Konto prüft sein Passwort, damit die Laufzeit nichts verrät.
                    passwoerter.pruefen(passwort, treffer.second)
                }
            }
            if (treffer == null || !passt || !treffer.first.aktiv) throw AnmeldungAbgelehnt()
            val (konto, alterHash) = treffer
            val neuerHash = if (passwoerter.brauchtNeuHash(alterHash)) passwortRechnen { passwoerter.hashen(passwort) } else null
            val token = neuesToken(zufall)
            // Erneut unter der Sperre prüfen: kam während der Rechnung ein neues Passwort oder eine Sperre, gilt die
            // Anmeldung nicht (sonst überlebte ihr Token den Widerruf, oder der Neu-Hash überschriebe das neue Passwort).
            val abgeschlossen = withContext(Dispatchers.IO) {
                db.anmeldungAbschliessen(konto.id, alterHash, neuerHash, sha256Hex(token), geraetName(herkunft.geraet), uhr())
            }
            if (!abgeschlossen) throw AnmeldungAbgelehnt()
            gelungen = true
            return AnmeldeAntwort(token, konto.name)
        } finally {
            // Jeder Weg schliesst den Versuch ab; auch ein unerwarteter Fehler zählt als Fehlschlag.
            if (gelungen) versuch.erfolg() else versuch.fehlschlag()
        }
    }

    override suspend fun ich(token: String): Ich {
        // Ein Hash oder Verweis als Bearer hat nie die Form eines Tokens und kommt so nie an die Datenbank.
        if (!TOKEN_FORM.matches(token)) throw NichtAngemeldet()
        return kontoZuHash(sha256Hex(token)).ich()
    }

    override suspend fun ichAusVerweis(hash: String): Ich {
        if (!HASH_FORM.matches(hash)) throw NichtAngemeldet()
        return kontoZuHash(hash).ich()
    }

    /** Konto des Aufrufers; der interne Aufrufer hat ein Systemkonto mit Admin-Rechten. Sonst [NichtAngemeldet]. */
    suspend fun konto(a: Aufrufer): Konto {
        if (a.intern) return SYSTEM_KONTO
        val v = a.verweis
        return when {
            v != null -> if (HASH_FORM.matches(v)) kontoZuHash(v) else throw NichtAngemeldet()
            TOKEN_FORM.matches(a.token) -> kontoZuHash(sha256Hex(a.token))
            else -> throw NichtAngemeldet()
        }
    }

    /** Widerruft genau den Token des Aufrufers (Bearer oder Verweis); unbekannt ist ohne Fehler. */
    override suspend fun abmelden(a: Aufrufer) {
        if (a.intern) return
        val hash = a.tokenHash()
        withContext(Dispatchers.IO) {
            beiTokenAbfrage()
            db.tokenKonto(hash)?.let { db.tokenLoeschen(it.id, hash) }
        }
        widerrufen(setOf(hash))
    }

    /** Die angemeldeten Geräte (Tokens) des Kontos von [a], neueste zuerst; das von [a] ist markiert. */
    suspend fun geraete(a: Aufrufer): List<Geraet> {
        val konto = konto(a)
        val eigener = if (a.intern) null else a.tokenHash()
        return withContext(Dispatchers.IO) { db.tokens(konto.id) }.map { t ->
            Geraet(t.hash.take(GERAET_ID_LAENGE), t.geraet, t.erstellt, t.zuletztGenutzt, t.hash == eigener)
        }
    }

    /**
     * Meldet das Gerät [id] (die ersten 16 Hex-Zeichen seines Token-Hashes) des eigenen Kontos ab; es wirkt sofort
     * (Cache, Hörer). Ein fremdes oder unbekanntes Gerät wirft [NichtGefunden].
     */
    suspend fun geraetAbmelden(a: Aufrufer, id: String) {
        val konto = konto(a)
        if (!GERAET_ID_FORM.matches(id)) throw NichtGefunden()
        val weg = withContext(Dispatchers.IO) {
            db.tokens(konto.id).map { it.hash }.filter { it.startsWith(id) }.filterTo(HashSet()) { db.tokenLoeschen(konto.id, it) }
        }
        if (weg.isEmpty()) throw NichtGefunden()
        widerrufen(weg)
    }

    /** Meldet alle Geräte des Kontos von [a] ab, auch das eigene. */
    suspend fun ueberallAbmelden(a: Aufrufer) {
        val konto = konto(a)
        widerrufen(withContext(Dispatchers.IO) { db.tokensLoeschen(konto.id) })
    }

    /**
     * Ändert das Passwort des Kontos von [a]. [alt] geht durch dieselbe [Anmeldebremse] (je Name und IP aus
     * [herkunft]) und dieselbe Rechenbegrenzung wie die Anmeldung, damit ein gestohlener Token das alte Passwort
     * nicht beliebig oft raten kann. Fehler: [KeinZugriff] mit [ALTES_PASSWORT_FALSCH], [UngueltigeEingabe] mit der
     * Regel aus [Passwoerter.passwortFehler], [ZuVieleVersuche][app.liber.server.backend.ZuVieleVersuche].
     * Danach sind alle anderen Tokens des Kontos widerrufen; der von [a] bleibt gültig.
     */
    suspend fun passwortAendern(a: Aufrufer, alt: String, neu: String, herkunft: Herkunft = Herkunft.UNBEKANNT) {
        val konto = konto(a)
        if (a.intern) throw KeinZugriff(ALTES_PASSWORT_FALSCH)
        // Unbrauchbare Eingaben kosten weder Hash noch Bremsplatz.
        Passwoerter.passwortFehler(neu)?.let { throw UngueltigeEingabe(it) }
        if (alt.isEmpty() || alt.length > Passwoerter.MAX_PASSWORT) throw KeinZugriff(ALTES_PASSWORT_FALSCH)
        val eigener = a.tokenHash()
        val versuch = bremse.versuchen(konto.name, herkunft.ip)
        var gelungen = false
        try {
            val alterHash = withContext(Dispatchers.IO) { db.nachName(konto.name) }
                ?.takeIf { it.first.id == konto.id }?.second ?: throw NichtAngemeldet()
            if (!passwortRechnen { passwoerter.pruefen(alt, alterHash) }) throw KeinZugriff(ALTES_PASSWORT_FALSCH)
            val neuerHash = passwortRechnen { passwoerter.hashen(neu) }
            // Erneut unter der Sperre prüfen: kam während der Rechnung ein anderes Passwort, eine Sperre oder ein
            // Widerruf dieses Tokens, gilt die Änderung nicht.
            val weg = withContext(Dispatchers.IO) {
                db.passwortWechseln(konto.id, alterHash, neuerHash, eigener)
                    ?: if (db.tokenKonto(eigener)?.aktiv == true) throw KeinZugriff(ALTES_PASSWORT_FALSCH) else throw NichtAngemeldet()
            }
            gelungen = true
            widerrufen(weg)
        } finally {
            if (gelungen) versuch.erfolg() else versuch.fehlschlag()
        }
    }

    /** Alle Konten nach Name (nur Admins, sonst [KeinZugriff] mit [KEINE_BERECHTIGUNG]). */
    suspend fun konten(a: Aufrufer): List<KontoInfo> {
        nurAdmin(a)
        return withContext(Dispatchers.IO) { db.alle() }.map { it.info() }
    }

    /**
     * Legt ein Konto an (nur Admins). Name nach [nameFehler], Passwort nach [Passwoerter.passwortFehler], beides
     * vor dem Hashen ([UngueltigeEingabe]); [NameVergeben] bei gleichem Namen in anderer Schreibung.
     */
    suspend fun kontoAnlegen(a: Aufrufer, k: KontoAnlegen): KontoInfo {
        nurAdmin(a)
        nameFehler(k.name)?.let { throw UngueltigeEingabe(it) }
        Passwoerter.passwortFehler(k.passwort)?.let { throw UngueltigeEingabe(it) }
        // Vergebener Name: ohne Rechnung ablehnen (die Datenbank prüft beim Anlegen trotzdem noch einmal).
        if (withContext(Dispatchers.IO) { db.nachName(k.name) } != null) throw NameVergeben()
        val hash = passwortRechnen { passwoerter.hashen(k.passwort) }
        val typ = if (k.admin) KontoTyp.ADMIN else KontoTyp.NORMAL
        val rechte = Rechte(admin = k.admin, aendern = k.aendern, loeschen = k.loeschen, hochladen = k.hochladen)
        val konto = withContext(Dispatchers.IO) { db.anlegen(k.name, hash, typ, rechte) }
        log.info("Konto angelegt ({})", typ.name.lowercase())
        return konto.info()
    }

    /**
     * Setzt Typ, Rechte und Aktiv-Schalter des Kontos [id] (nur Admins). [LetzterAdmin], wenn kein aktiver Admin
     * bliebe; [NichtGefunden] ohne Konto. Gesperrt: alle Tokens des Kontos sind sofort widerrufen. Sonst vergisst
     * der Cache das Konto, die neuen Rechte gelten mit der nächsten Anfrage.
     */
    suspend fun kontoAendern(a: Aufrufer, id: String, k: KontoAendern): KontoInfo {
        nurAdmin(a)
        val typ = if (k.admin) KontoTyp.ADMIN else KontoTyp.NORMAL
        val rechte = Rechte(admin = k.admin, aendern = k.aendern, loeschen = k.loeschen, hochladen = k.hochladen)
        val konto = withContext(Dispatchers.IO) { db.aendern(id, typ, rechte, k.aktiv) }
        if (!k.aktiv) widerrufen(withContext(Dispatchers.IO) { db.tokensLoeschen(id) })
        kontoVergessen(id)
        return konto.info()
    }

    /**
     * Ein Admin setzt dem Konto [id] ein neues Passwort (ohne das alte). Regeln wie [kontoAnlegen]; danach sind alle
     * Tokens des Kontos widerrufen (auch der eigene, wenn [id] das eigene Konto ist). [NichtGefunden] ohne Konto.
     */
    suspend fun kontoPasswortSetzen(a: Aufrufer, id: String, neu: String) {
        nurAdmin(a)
        Passwoerter.passwortFehler(neu)?.let { throw UngueltigeEingabe(it) }
        if (withContext(Dispatchers.IO) { db.nachId(id) } == null) throw NichtGefunden()
        val hash = passwortRechnen { passwoerter.hashen(neu) }
        // Zuerst der Hash: eine Anmeldung mit dem alten Passwort, die gerade rechnet, schliesst danach nicht mehr ab.
        val weg = withContext(Dispatchers.IO) {
            db.pwHashSetzen(id, hash)
            db.tokensLoeschen(id)
        }
        widerrufen(weg)
        kontoVergessen(id)
    }

    /** Löscht das Konto [id] samt seinen Zeilen (nur Admins); seine Tokens sind sofort widerrufen. [LetzterAdmin], [NichtGefunden]. */
    suspend fun kontoLoeschen(a: Aufrufer, id: String) {
        nurAdmin(a)
        widerrufen(withContext(Dispatchers.IO) { db.loeschen(id) })
        kontoVergessen(id)
        log.info("Konto gelöscht")
    }

    private suspend fun nurAdmin(a: Aufrufer) {
        if (!konto(a).rechte().admin) throw KeinZugriff(KEINE_BERECHTIGUNG)
    }

    private fun Konto.info() = KontoInfo(
        id = id,
        name = name,
        admin = typ == KontoTyp.ADMIN,
        aendern = darfAendern,
        loeschen = darfLoeschen,
        hochladen = darfHochladen,
        aktiv = aktiv,
        erstellt = erstellt,
        zuletztGesehen = zuletztGesehen,
    )

    /** Entfernt [hashes] sofort aus dem Cache und meldet sie den Hörern (die Tokens selbst löscht der Aufrufer). */
    fun widerrufen(hashes: Set<String>) {
        if (hashes.isEmpty()) return
        stand.incrementAndGet()
        hashes.forEach { cache.remove(it) }
        // Jeder Hörer für sich: ein fehlerhafter hält weder die anderen noch den Widerruf auf.
        for (h in hoerer) {
            try {
                h(hashes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ohne Hashes im Log: nur Anzahl und Art des Fehlers.
                log.warn("Widerruf: Hörer fehlgeschlagen ({} Token, {})", hashes.size, e.javaClass.simpleName)
            }
        }
    }

    /** Vergisst alle gemerkten Tokens des Kontos [benutzerId] (z. B. nach geänderten Rechten); die Tokens bleiben gültig. */
    fun kontoVergessen(benutzerId: String) {
        stand.incrementAndGet()
        cache.entries.removeIf { it.value.konto.id == benutzerId }
    }

    /** [hoerer] bekommt die Hashes jedes Widerrufs (z. B. für die Zuordnung im PubProxy). */
    fun beimWiderruf(hoerer: (Set<String>) -> Unit) {
        this.hoerer += hoerer
    }

    private suspend fun kontoZuHash(hash: String): Konto {
        val jetzt = uhr()
        cache[hash]?.let { e -> if (jetzt < e.bis) return e.konto else cache.remove(hash, e) }
        val vorher = stand.get()
        val konto = withContext(Dispatchers.IO) {
            beiTokenAbfrage()
            db.tokenKonto(hash)?.also { k ->
                if (k.aktiv) {
                    db.tokenGenutzt(hash, jetzt)
                    db.gesehen(k.id, jetzt)
                }
            }
        }
        if (konto == null || !konto.aktiv) throw NichtAngemeldet()
        // Kam inzwischen ein Widerruf, könnte das Ergebnis veraltet sein: dann nicht merken.
        cache[hash] = Eintrag(konto, jetzt + cacheMs)
        if (stand.get() != vorher) cache.remove(hash)
        return konto
    }

    private suspend fun <T> passwortRechnen(block: () -> T): T =
        rechnen.withPermit { withContext(Dispatchers.Default) { block() } }

    private fun Konto.ich() = Ich(id, name)
}
