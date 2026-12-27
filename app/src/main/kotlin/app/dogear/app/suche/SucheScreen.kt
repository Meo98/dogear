package app.dogear.app.suche

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.BuchKachel
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.FundCover
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import app.dogear.shared.Art
import app.dogear.shared.BuchKurz
import app.dogear.shared.Fund
import app.dogear.shared.Suchergebnis

@Composable
fun SucheScreen(vm: SucheViewModel, api: ServerApi, onBuch: (BuchKurz) -> Unit, modifier: Modifier = Modifier) {
    val text by vm.text.collectAsStateWithLifecycle()
    val ergebnis by vm.ergebnis.collectAsStateWithLifecycle()
    val meldung by vm.meldung.collectAsStateWithLifecycle()
    val anfordernd by vm.anfordernd.collectAsStateWithLifecycle()
    val blatt by vm.blatt.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(meldung) {
        val m = meldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.meldungGezeigt()
    }
    Scaffold(modifier, snackbarHost = { SnackbarHost(snackbar) }, contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0)) { innen ->
        Column(Modifier.padding(innen).fillMaxSize()) {
            OutlinedTextField(
                value = text,
                onValueChange = vm::textAendern,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                singleLine = true,
                label = { Text("Titel, Autor oder Reihe") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (text.isNotEmpty()) {
                        IconButton(onClick = { vm.textAendern("") }) { Icon(Icons.Default.Clear, contentDescription = "Leeren") }
                    }
                },
            )
            when (val e = ergebnis) {
                null -> Unit
                Laden.Laeuft -> LadeAnzeige()
                is Laden.Fehler -> FehlerAnzeige(e.text, vm::nochmals)
                is Laden.Fertig -> Treffer(e.wert, api, anfordernd, onBuch, vm)
            }
        }
    }
    blatt?.let { AngeboteBlatt(it, vm) }
}

@Composable
private fun Treffer(
    e: Suchergebnis,
    api: ServerApi,
    anfordernd: Set<String>,
    onBuch: (BuchKurz) -> Unit,
    vm: SucheViewModel,
) {
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (e.bibliothek.isNotEmpty()) {
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("In deiner Bibliothek", style = MaterialTheme.typography.titleMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(e.bibliothek, key = { it.id }) { b -> BuchKachel(b, api, { onBuch(b) }, Modifier.width(110.dp)) }
                    }
                }
            }
        }
        item { Text("Aus deinen Quellen", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium) }
        e.quellenHinweis?.let { h ->
            item { Text(h, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
        }
        if (e.quellenHinweis == null && e.quellen.isEmpty()) {
            item { Text("Keine Treffer in den Quellen.", Modifier.padding(horizontal = 16.dp)) }
        }
        items(e.quellen, key = { it.quelleId }) { f -> FundZeile(f, api, anfordernd, vm) }
    }
}

@Composable
private fun FundZeile(f: Fund, api: ServerApi, anfordernd: Set<String>, vm: SucheViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FundCover(f.coverUrl, f.titel, api, Modifier.width(72.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(f.titel, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val zeile = listOfNotNull(f.autoren.takeIf { it.isNotEmpty() }?.joinToString(", "), f.jahr?.toString()).joinToString(" · ")
            if (zeile.isNotEmpty()) Text(zeile, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { vm.anfordern(f, Art.BUCH) },
                    enabled = "${f.quelleId}|BUCH" !in anfordernd,
                ) { Text("Buch anfordern") }
                OutlinedButton(
                    onClick = { vm.anfordern(f, Art.HOERBUCH) },
                    enabled = "${f.quelleId}|HOERBUCH" !in anfordernd,
                ) { Text("Hörbuch anfordern") }
            }
            TextButton(onClick = { vm.blattOeffnen(f) }) { Text("Andere Version") }
        }
    }
}
