package app.dogear.app.offline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.app.hoeren.WiedergabeZustand
import app.dogear.app.ui.Cover
import app.dogear.shared.BuchKurz

/** Rückfrage vor dem Löschen eines Downloads; der Lesestand bleibt in jedem Fall. */
@Composable
fun LoeschenDialog(titel: String, onBestaetigt: () -> Unit, onAbbrechen: () -> Unit) {
    AlertDialog(
        onDismissRequest = onAbbrechen,
        text = { Text("„$titel“ vom Gerät löschen? Dein Fortschritt bleibt erhalten.") },
        confirmButton = { TextButton(onClick = onBestaetigt) { Text("Löschen") } },
        dismissButton = { TextButton(onClick = onAbbrechen) { Text("Abbrechen") } },
    )
}

/** Zeile unter dem Titel: Zustand oder Grösse. */
internal fun zustandText(d: Download): String = when (d.zustand) {
    DownloadZustand.WARTET -> "Wartet auf Verbindung …"
    DownloadZustand.LAEDT -> "Wird heruntergeladen … ${(d.anteil * 100).toInt()} %"
    DownloadZustand.FEHLER -> d.fehler ?: "Fehlgeschlagen"
    DownloadZustand.FERTIG -> groesseText(d.groesse)
}

/** Vollbild-Seite «Downloads»: belegter und freier Platz, Liste mit Löschen, Tipp öffnet das Detail. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    vm: DownloadsViewModel,
    api: ServerApi,
    hoerZustand: WiedergabeZustand,
    onZurueck: () -> Unit,
    onBuch: (String) -> Unit,
    onWiedergabeStoppen: () -> Unit,
) {
    val eintraege by vm.eintraege.collectAsStateWithLifecycle()
    val belegt by vm.belegt.collectAsStateWithLifecycle()
    // Der freie Platz ändert sich mit jeder Änderung der Belegung.
    val frei = remember(belegt) { vm.frei() }
    var frage by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Downloads") },
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                },
            )
        },
    ) { innen ->
        Column(Modifier.padding(innen).fillMaxSize()) {
            Text(
                "Belegt: ${groesseText(belegt)} · Frei: ${groesseText(frei)}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (eintraege.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Noch nichts heruntergeladen", style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(eintraege, key = { it.buchId }) { d ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onBuch(d.buchId) }.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Cover(BuchKurz(d.buchId, d.titel, null, null, d.format, 0L, null), api, Modifier.width(48.dp))
                            Column(Modifier.weight(1f)) {
                                Text(d.titel, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(zustandText(d), style = MaterialTheme.typography.bodyMedium)
                            }
                            IconButton(onClick = { frage = d.buchId }) {
                                Icon(Icons.Default.Delete, contentDescription = "Löschen")
                            }
                        }
                    }
                }
            }
        }
    }
    val wahl = frage?.let { id -> eintraege.firstOrNull { it.buchId == id } }
    if (wahl != null) {
        LoeschenDialog(
            titel = wahl.titel,
            onBestaetigt = {
                frage = null
                if (hoerZustand.buchId == wahl.buchId) onWiedergabeStoppen()
                vm.loeschen(wahl.buchId)
            },
            onAbbrechen = { frage = null },
        )
    }
}
