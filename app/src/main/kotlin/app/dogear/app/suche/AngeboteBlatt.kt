package app.dogear.app.suche

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.dogear.app.ui.Laden
import app.dogear.shared.Angebot
import app.dogear.shared.Art

/** Blatt «Andere Version»: wählbare Angebote zu einem Fund; Tipp fordert genau dieses Angebot an. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AngeboteBlatt(blatt: Blatt, vm: SucheViewModel) {
    ModalBottomSheet(onDismissRequest = vm::blattSchliessen) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(blatt.fund.titel, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(blatt.art == Art.BUCH, { vm.blattArt(Art.BUCH) }, { Text("Buch") })
                FilterChip(blatt.art == Art.HOERBUCH, { vm.blattArt(Art.HOERBUCH) }, { Text("Hörbuch") })
            }
            when (val a = blatt.angebote) {
                Laden.Laeuft -> CircularProgressIndicator()
                is Laden.Fehler -> {
                    Text(a.text, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = vm::blattNochmals) { Text("Nochmals") }
                }
                is Laden.Fertig -> if (a.wert.isEmpty()) {
                    Text("Keine Angebote gefunden.")
                } else {
                    LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(a.wert, key = { it.angebotId }) { o ->
                            AngebotZeile(o) {
                                vm.anfordern(blatt.fund, blatt.art, o.angebotId)
                                vm.blattSchliessen()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AngebotZeile(o: Angebot, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp)) {
        Text(o.titel, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
        val teile = listOfNotNull(o.format?.uppercase(), o.groesse?.let { groesseText(it) }, o.quelle)
        Text(teile.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    }
}

/** Dateigrösse knapp: «12.3 MB» bzw. «850 kB». */
fun groesseText(bytes: Long): String =
    if (bytes >= 1_000_000) "%.1f MB".format(java.util.Locale.US, bytes / 1_000_000.0) else "${bytes / 1000} kB"
