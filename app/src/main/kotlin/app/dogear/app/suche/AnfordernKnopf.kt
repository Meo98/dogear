package app.dogear.app.suche

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Volltext-Knopf zum Anfordern, von Trefferliste und Fund-Detail geteilt. Läuft die Anforderung, zeigt
 * er einen Fortschrittskreis; ist sie erledigt, «Angefordert». In beiden Fällen ist er gesperrt.
 */
@Composable
fun AnfordernKnopf(
    text: String,
    laeuft: Boolean,
    erledigt: Boolean,
    gefuellt: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onClick: () -> Unit,
) {
    val inhalt: @Composable RowScope.() -> Unit = {
        when {
            laeuft -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            !erledigt -> Icon(Icons.Default.Add, contentDescription = null, Modifier.size(16.dp))
        }
        Spacer(Modifier.width(4.dp))
        Text(if (erledigt) "Angefordert" else text, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
    val aktiv = !laeuft && !erledigt
    val padding = PaddingValues(horizontal = 8.dp)
    if (gefuellt) Button(onClick, modifier, enabled = aktiv, contentPadding = padding, content = inhalt)
    else OutlinedButton(onClick, modifier, enabled = aktiv, contentPadding = padding, content = inhalt)
}
