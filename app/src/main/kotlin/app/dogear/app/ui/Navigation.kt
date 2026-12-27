package app.dogear.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import app.dogear.app.lesen.comic.ComicReaderScreen
import app.dogear.app.lesen.comic.ComicReaderViewModel
import app.dogear.app.lesen.readium.LeseEinstellungenSpeicher
import app.dogear.app.lesen.readium.Publikationen
import app.dogear.app.lesen.readium.ReadiumReaderScreen
import app.dogear.app.lesen.readium.ReadiumReaderViewModel
import androidx.compose.ui.platform.LocalContext
import app.dogear.shared.BuchFormat
import java.util.UUID
import app.dogear.app.start.StartScreen
import app.dogear.app.start.StartViewModel
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.SitzungZustand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
        // Eigene ViewModels: nach dem Abmelden startet die Anmeldung frisch (mit der bisherigen Adresse).
        EigeneViewModels {
            val vm: AnmeldenViewModel = viewModel(factory = AnmeldenViewModel.Fabrik(api, sitzung))
            AnmeldenScreen(vm)
        }
    } else {
        Hauptansicht(api, sitzung)
    }
}

private data class Geladen(val zustand: SitzungZustand?)

/** ViewModel-Schlüssel einer Sitzung: nach Abmelden + Anmelden gibt es neue, frisch geladene Instanzen. */
fun sitzungsSchluessel(art: String, sitzungId: String) = "$art-$sitzungId"

@Composable
private fun Hauptansicht(api: ServerApi, sitzung: Sitzung) {
    var aktuell by rememberSaveable { mutableStateOf(Ziel.START) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    // Neue Kennung je Anmeldung: rememberSaveable überlebt Drehen, aber nicht das Verlassen der Hauptansicht.
    val sitzungId = rememberSaveable { UUID.randomUUID().toString() }
    // Offener Leser: Buch-ID, Titel und Format; solange gesetzt, liegt der Leser über dem Detail.
    var leser by rememberSaveable { mutableStateOf<Triple<String, String, BuchFormat>?>(null) }
    val kontext = LocalContext.current
    val publikationen = remember(api) { Publikationen(kontext, api) }
    val leseEinstellungen = remember { LeseEinstellungenSpeicher(kontext) }
    val buch = detailId
    if (buch != null) {
        val lesen = leser
        if (lesen != null) {
            val (id, titel, format) = lesen
            // Eigene ViewModels je Öffnung: Schliessen gibt die Publication frei, Wiederöffnen lädt den Server-Stand neu.
            key(id) {
                EigeneViewModels {
                    if (format == BuchFormat.EPUB || format == BuchFormat.PDF) {
                        val rvm: ReadiumReaderViewModel = viewModel(
                            factory = ReadiumReaderViewModel.Fabrik(api, id, format, publikationen, leseEinstellungen),
                        )
                        ReadiumReaderScreen(rvm, titel, onZurueck = { leser = null })
                    } else {
                        val rvm: ComicReaderViewModel = viewModel(factory = ComicReaderViewModel.Fabrik(api, id))
                        ComicReaderScreen(rvm, api, id, titel, onZurueck = { leser = null })
                    }
                }
            }
            return
        }
        BackHandler { detailId = null }
        key(buch) {
            EigeneViewModels {
                val vm: DetailViewModel = viewModel(factory = DetailViewModel.Fabrik(api, buch))
                DetailScreen(vm, api, onZurueck = { detailId = null }, onLesen = { d ->
                    when (d.kurz.format) {
                        BuchFormat.CBR, BuchFormat.CBZ, BuchFormat.EPUB, BuchFormat.PDF -> leser = Triple(d.kurz.id, d.kurz.titel, d.kurz.format)
                        else -> Unit
                    }
                })
            }
        }
        return
    }
    val startVm: StartViewModel = viewModel(key = sitzungsSchluessel("start", sitzungId), factory = StartViewModel.Fabrik(api))
    val bibVm: BibliothekViewModel = viewModel(key = sitzungsSchluessel("bibliothek", sitzungId), factory = BibliothekViewModel.Fabrik(api))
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
            Ziel.VERLAUF -> Box(m.fillMaxSize()) {
                Text(aktuell.platzhalter, Modifier.align(Alignment.Center))
                KontoMenue(sitzung, Modifier.align(Alignment.TopEnd))
            }
            else -> Box(m.fillMaxSize(), contentAlignment = Alignment.Center) { Text(aktuell.platzhalter) }
        }
    }
}

/** Menü oben rechts: Abmelden (auch zum Wechseln des Servers). Die Anmeldung belegt die bisherige Adresse vor. */
@Composable
private fun KontoMenue(sitzung: Sitzung, modifier: Modifier = Modifier) {
    var offen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box(modifier) {
        IconButton(onClick = { offen = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "Konto")
        }
        DropdownMenu(expanded = offen, onDismissRequest = { offen = false }) {
            DropdownMenuItem(
                text = { Text("Abmelden") },
                onClick = {
                    offen = false
                    scope.launch { sitzung.abmelden() }
                },
            )
        }
    }
}
