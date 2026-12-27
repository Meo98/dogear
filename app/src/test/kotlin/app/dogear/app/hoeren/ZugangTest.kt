package app.dogear.app.hoeren

import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import android.os.Bundle
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// SessionCommand braucht Bundle, darum Robolectric.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZugangTest {
    private val eigeneUid = 10_123
    private val starten = SessionCommand(AKTION_STARTEN, Bundle.EMPTY)

    @Test
    fun eigeneUidDarfAlles() {
        val z = zugang(uid = eigeneUid, eigeneUid = eigeneUid, vertraut = false)
        assertEquals(Zugang.EIGEN, z)
        val befehle = verbindungsBefehle(z)
        assertTrue(befehle.sitzung.contains(starten))
        assertTrue(befehle.spieler.contains(Player.COMMAND_SET_MEDIA_ITEM))
        assertTrue(befehle.spieler.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        assertTrue(befehle.extrasErlaubt)
    }

    @Test
    fun vertrauterFremderNurSteuern() {
        val z = zugang(uid = 1000, eigeneUid = eigeneUid, vertraut = true)
        assertEquals(Zugang.VERTRAUT, z)
        val befehle = verbindungsBefehle(z)
        assertFalse(befehle.sitzung.contains(starten))
        assertFalse(befehle.spieler.contains(Player.COMMAND_SET_MEDIA_ITEM))
        assertFalse(befehle.spieler.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        // Abspielen, Pause und Springen bleiben für Sperrbildschirm und Kopfhörer.
        assertTrue(befehle.spieler.contains(Player.COMMAND_PLAY_PAUSE))
        assertTrue(befehle.spieler.contains(Player.COMMAND_SEEK_BACK))
        assertFalse(befehle.extrasErlaubt)
    }

    @Test
    fun unvertrauterFremderDarfNurAbspielenUndSpringen() {
        // Z. B. ein Medien-Widget (Benachrichtigungszugriff), das Dogear wegen der Paket-Sichtbarkeit
        // nicht als vertraut erkennen kann: angenommen, aber eingeschränkt.
        val z = zugang(uid = 10_999, eigeneUid = eigeneUid, vertraut = false)
        assertEquals(Zugang.FREMD, z)
        val befehle = verbindungsBefehle(z)
        for (c in listOf(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA,
        )) {
            assertTrue(befehle.spieler.contains(c), "Befehl $c fehlt")
        }
        for (c in listOf(
            Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS, Player.COMMAND_SET_PLAYLIST_METADATA,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_SET_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_GET_TIMELINE, Player.COMMAND_RELEASE,
        )) {
            assertFalse(befehle.spieler.contains(c), "Befehl $c erlaubt")
        }
        // Keine eigenen Befehle und keine Session-Befehle, keine Extras (Buch, Kapitel, Fehler).
        assertFalse(befehle.sitzung.contains(starten))
        assertFalse(befehle.sitzung.contains(SessionCommand(AKTION_STOPPEN_SICHERN, Bundle.EMPTY)))
        assertTrue(befehle.sitzung.commands.isEmpty())
        assertFalse(befehle.extrasErlaubt)
        assertTrue(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.contains(Player.COMMAND_SET_MEDIA_ITEM))
    }
}
