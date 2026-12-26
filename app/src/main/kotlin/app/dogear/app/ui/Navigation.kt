package app.dogear.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.dogear.app.anmelden.AnmeldenScreen
import app.dogear.app.anmelden.AnmeldenViewModel
import app.dogear.app.bibliothek.BibliothekScreen
import app.dogear.app.bibliothek.BibliothekViewModel
import app.dogear.app.detail.DetailScreen
import app.dogear.app.detail.DetailViewModel
import app.dogear.app.start.StartScreen
import app.dogear.app.start.StartViewModel
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.SitzungZustand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private enum class Ziel(val titel: String, val icon: ImageVector, val platzhalter: String) {
    START("Start", Icons.Default.Home, "Start"),
    BIBLIOTHEK("Bibliothek", Icons.AutoMirrored.Filled.List, "Bibliothek"),
    SUCHEN("Suchen", Icons.Default.Search, "Suchen kommt in Teil 3"),
    VERLAUF("Verlauf", Icons.Default.DateRange, "kommt in Teil 3"),
}

/** Ohne Sitzung Anmeldung, sonst die untere Leiste mit den vier Zielen. */
@Composable
fun Navigation(sitzung: Sitzung, api: ServerApi) {
    // Erst nach dem ersten DataStore-Lesen entscheiden, sonst blitzt kurz die Anmeldung auf.
    val fluss = remember(sitzung) { sitzung.zustand.map { Geladen(it) } }
    val geladen by fluss.collectAsStateWithLifecycle(initialValue = null)
    val g = geladen ?: return
    if (g.zustand == null) {
        val vm: AnmeldenViewModel = viewModel(factory = AnmeldenViewModel.Fabrik(api, sitzung))
        AnmeldenScreen(vm)
    } else {
        Hauptansicht(api)
    }
}

private data class Geladen(val zustand: SitzungZustand?)

@Composable
private fun Hauptansicht(api: ServerApi) {
    var aktuell by rememberSaveable { mutableStateOf(Ziel.START) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    val buch = detailId
    if (buch != null) {
        BackHandler { detailId = null }
        val vm: DetailViewModel = viewModel(key = "detail-$buch", factory = DetailViewModel.Fabrik(api, buch))
        // Der Leser kommt in Task 8; bis dahin tut «Lesen» nichts.
        DetailScreen(vm, api, onZurueck = { detailId = null }, onLesen = {})
        return
    }
    val startVm: StartViewModel = viewModel(factory = StartViewModel.Fabrik(api))
    val bibVm: BibliothekViewModel = viewModel(factory = BibliothekViewModel.Fabrik(api))
    Scaffold(
        bottomBar = {
            NavigationBar {
                Ziel.entries.forEach { z ->
                    NavigationBarItem(
                        selected = aktuell == z,
                        onClick = { aktuell = z },
                        icon = { Icon(z.icon, contentDescription = null) },
                        label = { Text(z.titel) },
                    )
                }
            }
        },
    ) { innen ->
        val m = Modifier.padding(innen)
        when (aktuell) {
            Ziel.START -> StartScreen(startVm, api, onSuchen = { aktuell = Ziel.SUCHEN }, onBuch = { detailId = it.id }, modifier = m)
            Ziel.BIBLIOTHEK -> BibliothekScreen(bibVm, api, onBuch = { detailId = it.id }, modifier = m)
            else -> Box(m.fillMaxSize(), contentAlignment = Alignment.Center) { Text(aktuell.platzhalter) }
        }
    }
}
