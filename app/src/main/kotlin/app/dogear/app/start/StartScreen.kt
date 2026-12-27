package app.dogear.app.start

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.BuchKachel
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import app.dogear.shared.BuchKurz

@Composable
fun StartScreen(
    vm: StartViewModel,
    api: ServerApi,
    onSuchen: () -> Unit,
    onBuch: (BuchKurz) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Zurück vom Leser oder aus dem Hintergrund: Fortschritt und «Weiterlesen» neu holen.
    LifecycleResumeEffect(Unit) { vm.aktualisieren(); onPauseOrDispose {} }
    val z by vm.zustand.collectAsStateWithLifecycle()
    val offline by vm.offline.collectAsStateWithLifecycle()
    val heruntergeladen by vm.heruntergeladen.collectAsStateWithLifecycle()
    when (val s = z) {
        Laden.Laeuft -> LadeAnzeige(modifier)
        is Laden.Fehler ->
            if (offline && heruntergeladen.isNotEmpty()) {
                OfflineStart(s.text, heruntergeladen, api, vm::nochmals, onBuch, modifier)
            } else {
                FehlerAnzeige(s.text, vm::nochmals, modifier)
            }
        is Laden.Fertig -> StartInhalt(s.wert, api, onSuchen, onBuch, modifier)
    }
}

@Composable
private fun StartInhalt(
    d: StartDaten,
    api: ServerApi,
    onSuchen: () -> Unit,
    onBuch: (BuchKurz) -> Unit,
    modifier: Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            OutlinedCard(Modifier.fillMaxWidth().clickable(onClick = onSuchen)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, contentDescription = null)
                    Text("Suchen", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (d.weiter.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Reihe("Weiterlesen & Weiterhören", d.weiter, api, onBuch) }
        }
        if (d.neu.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Reihe("Neu hinzugefügt", d.neu, api, onBuch) }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Meine Bücher", style = MaterialTheme.typography.titleMedium)
        }
        items(d.alle, key = { it.id }) { b -> BuchKachel(b, api, { onBuch(b) }) }
    }
}

/** Ohne Verbindung: die Meldung mit «Nochmals» und darunter, was auf dem Gerät liegt. */
@Composable
private fun OfflineStart(
    text: String,
    heruntergeladen: List<BuchKurz>,
    api: ServerApi,
    nochmals: () -> Unit,
    onBuch: (BuchKurz) -> Unit,
    modifier: Modifier,
) {
    androidx.compose.foundation.layout.Column(
        modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text, color = MaterialTheme.colorScheme.error)
            androidx.compose.material3.Button(onClick = nochmals) { Text("Nochmals") }
        }
        Reihe("Heruntergeladen", heruntergeladen, api, onBuch)
    }
}

@Composable
private fun Reihe(titel: String, buecher: List<BuchKurz>, api: ServerApi, onBuch: (BuchKurz) -> Unit) {
    androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(titel, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(buecher, key = { it.id }) { b -> BuchKachel(b, api, { onBuch(b) }, Modifier.width(110.dp)) }
        }
    }
}
