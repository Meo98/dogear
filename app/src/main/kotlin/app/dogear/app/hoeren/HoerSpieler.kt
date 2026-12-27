package app.dogear.app.hoeren

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * Der Player, den die Session nach aussen zeigt. Systemoberflächen (Sperrbildschirm,
 * Benachrichtigung, Kopfhörer-Doppel-/Dreifachklick, Bluetooth) kennen nur «Weiter/Zurück»;
 * bei Hörbüchern heisst das ±30 s statt ganze Dateien. Alle Sprünge gehen über die
 * Buchzeit, auch über Spurgrenzen.
 *
 * [vorAbspielen] bekommt den eigentlichen Start und darf ihn verzögern (Server-Stand prüfen);
 * [beiPause] meldet ein Anhalten, damit eine solche Prüfung verworfen wird.
 */
@OptIn(UnstableApi::class)
internal class HoerSpieler(
    player: Player,
    private val achse: () -> Zeitachse?,
    private val vorAbspielen: (abspielen: () -> Unit) -> Unit,
    private val beiPause: () -> Unit,
) : ForwardingPlayer(player) {

    override fun play() = vorAbspielen { super.play() }

    override fun pause() {
        beiPause()
        super.pause()
    }

    override fun seekToNext() = springen(Player.COMMAND_SEEK_TO_NEXT)
    override fun seekToNextMediaItem() = springen(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
    override fun seekToPrevious() = springen(Player.COMMAND_SEEK_TO_PREVIOUS)
    override fun seekToPreviousMediaItem() = springen(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
    override fun seekForward() = springen(Player.COMMAND_SEEK_FORWARD)
    override fun seekBack() = springen(Player.COMMAND_SEEK_BACK)

    // Weiter/Zurück ist immer möglich, solange gesprungen werden kann (auch in der ersten/letzten Spur).
    override fun getAvailableCommands(): Player.Commands {
        val c = super.getAvailableCommands()
        if (!c.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return c
        return c.buildUpon().addAll(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        ).build()
    }

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    private fun springen(befehl: Int) {
        val delta = systemSprung(befehl) ?: return
        val a = achse() ?: return
        val (spur, ms) = a.verschoben(currentMediaItemIndex, currentPosition, delta)
        seekTo(spur, ms)
    }
}
