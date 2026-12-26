package ch.buecherei.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Akzent: Tannengrün. Dynamische Farben bewusst aus, die Marke soll gleich bleiben. */
private val Tannengruen = Color(0xFF2E6B4F)

private val Hell = lightColorScheme(
    primary = Tannengruen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB7EFD0),
    onPrimaryContainer = Color(0xFF002114),
    secondary = Color(0xFF4D6357),
    background = Color(0xFFF6FBF6),
    surface = Color(0xFFF6FBF6),
)

private val Dunkel = darkColorScheme(
    primary = Color(0xFF9CD3B5),
    onPrimary = Color(0xFF003824),
    primaryContainer = Color(0xFF14513A),
    onPrimaryContainer = Color(0xFFB7EFD0),
    secondary = Color(0xFFB3CCBD),
    background = Color(0xFF101512),
    surface = Color(0xFF101512),
)

@Composable
fun BuechereiThema(dunkel: Boolean = isSystemInDarkTheme(), inhalt: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dunkel) Dunkel else Hell, content = inhalt)
}
