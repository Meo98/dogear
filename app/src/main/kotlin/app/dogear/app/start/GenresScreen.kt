package app.dogear.app.start

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import app.dogear.shared.GenreWahl

/** Lieblingsgenres wählen (höchstens [MAX_GENRES]); nach dem Speichern ruft [onFertig] auf. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenresScreen(vm: GenresViewModel, onZurueck: () -> Unit, onFertig: () -> Unit) {
    val z by vm.zustand.collectAsStateWithLifecycle()
    val gespeichert by vm.gespeichert.collectAsStateWithLifecycle()
    val fehler by vm.fehler.collectAsStateWithLifecycle()
    LaunchedEffect(gespeichert) { if (gespeichert) onFertig() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Lieblingsgenres") },
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                },
            )
        },
    ) { innen ->
        when (val s = z) {
            Laden.Laeuft -> LadeAnzeige(Modifier.padding(innen))
            is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmals, Modifier.padding(innen))
            is Laden.Fertig -> Auswahl(s.wert, fehler, vm, Modifier.padding(innen))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Auswahl(genres: List<GenreWahl>, fehler: String?, vm: GenresViewModel, modifier: Modifier) {
    val anzahl = genres.count { it.gewaehlt }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Wähle, wovon du mehr sehen willst.", style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            genres.forEach { g ->
                FilterChip(
                    selected = g.gewaehlt,
                    onClick = { vm.umschalten(g.schluessel) },
                    // Bei acht Genres sind die übrigen gesperrt; gewählte bleiben zum Abwählen offen.
                    enabled = g.gewaehlt || anzahl < MAX_GENRES,
                    label = { Text(if (g.ausLesen) "${g.name} · aus deinem Lesen" else g.name) },
                )
            }
        }
        Text("$anzahl von $MAX_GENRES gewählt", style = MaterialTheme.typography.bodySmall)
        fehler?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = vm::speichern, Modifier.fillMaxWidth()) { Text("Speichern") }
    }
}
