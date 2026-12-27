package app.dogear.app.hoeren

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Cover
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz

/** Kurzleiste über der unteren Leiste: Cover, Titel, ▶/⏸; Tippen öffnet den Player. */
@Composable
fun MiniPlayer(
    z: WiedergabeZustand,
    api: ServerApi,
    onOeffnen: () -> Unit,
    onAbspielenPause: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val id = z.buchId ?: return
    Surface(modifier.fillMaxWidth().clickable(onClick = onOeffnen), tonalElevation = 3.dp) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(
                BuchKurz(id, z.titel, z.autor, null, BuchFormat.HOERBUCH, 0L, null),
                api,
                Modifier.width(40.dp),
            )
            Text(
                z.titel,
                Modifier.weight(1f).padding(horizontal = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onAbspielenPause) {
                Icon(
                    if (z.laeuft) Symbole.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (z.laeuft) "Pause" else "Abspielen",
                )
            }
        }
    }
}
