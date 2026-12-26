package ch.buecherei.app.ui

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
import ch.buecherei.app.anmelden.AnmeldenScreen
import ch.buecherei.app.anmelden.AnmeldenViewModel
import ch.buecherei.app.daten.ServerApi
import ch.buecherei.app.daten.Sitzung
import ch.buecherei.app.daten.SitzungZustand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private enum class Ziel(val titel: String, val icon: ImageVector, val platzhalter: String) {
    START("Start", Icons.Default.Home, "Weiterlesen kommt in Teil 2"),
    BIBLIOTHEK("Bibliothek", Icons.AutoMirrored.Filled.List, "Bibliothek kommt in Teil 2"),
    SUCHEN("Suchen", Icons.Default.Search, "kommt in Teil 3"),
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
        Hauptansicht()
    }
}

private data class Geladen(val zustand: SitzungZustand?)

@Composable
private fun Hauptansicht() {
    var aktuell by rememberSaveable { mutableStateOf(Ziel.START) }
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
        Box(Modifier.fillMaxSize().padding(innen), contentAlignment = Alignment.Center) {
            Text(aktuell.platzhalter)
        }
    }
}
