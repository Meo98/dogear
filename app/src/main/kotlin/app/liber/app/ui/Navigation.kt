package app.liber.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import app.liber.app.hoeren.MiniPlayer
import app.liber.app.hoeren.PlayerScreen
import app.liber.app.hoeren.PlayerViewModel
import app.liber.app.hoeren.Schlaftimer
import app.liber.app.hoeren.WiedergabeVerbindung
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.liber.app.anmelden.AnmeldenScreen
import app.liber.app.anmelden.AnmeldenViewModel
import app.liber.app.bibliothek.BibliothekScreen
import app.liber.app.bibliothek.BibliothekViewModel
import app.liber.app.detail.DetailScreen
import app.liber.app.detail.DetailViewModel
import app.liber.app.detail.lesbar
import app.liber.app.offline.DownloadsScreen
import app.liber.app.offline.DownloadsViewModel
import app.liber.app.App
import app.liber.app.lesen.comic.ComicQuelle
import app.liber.app.lesen.comic.ComicReaderScreen
import app.liber.app.lesen.comic.ComicReaderViewModel
import app.liber.app.lesen.readium.LeseEinstellungenSpeicher
import app.liber.app.lesen.readium.Publikationen
import app.liber.app.lesen.readium.ReadiumReaderScreen
import app.liber.app.lesen.readium.ReadiumReaderViewModel
import androidx.compose.ui.platform.LocalContext
import app.liber.shared.BuchFormat
import java.util.UUID
import app.liber.app.start.StartScreen
import app.liber.app.anfragen.AnfragenScreen
import app.liber.app.anfragen.AnfragenViewModel
import app.liber.app.verlauf.VerlaufScreen
import app.liber.app.verlauf.VerlaufViewModel
import app.liber.app.verwaltung.BearbeitenScreen
import app.liber.app.verwaltung.BearbeitenViewModel
import app.liber.app.verwaltung.RechteViewModel
import app.liber.app.verwaltung.VerwaltungScreen
import app.liber.app.verwaltung.VerwaltungViewModel
import app.liber.app.verwaltung.irgendeinRecht
import app.liber.app.verwaltung.IgnoriertViewModel
import app.liber.app.verwaltung.KontenViewModel
import app.liber.app.verwaltung.kann
import app.liber.app.konto.KontoScreen
import app.liber.app.konto.KontoViewModel
import app.liber.app.konto.datum
import app.liber.shared.Faehigkeit
import app.liber.app.suche.SucheScreen
import app.liber.app.suche.SucheViewModel
import app.liber.app.start.GenresScreen
import app.liber.app.start.GenresViewModel
import app.liber.app.start.StartViewModel
import app.liber.app.suche.FundDetailScreen
import app.liber.app.suche.FundDetailViewModel
import app.liber.shared.LiberJson
import app.liber.shared.Fund
import kotlinx.serialization.SerializationException
import app.liber.app.daten.ServerApi
import app.liber.app.daten.Sitzung
import app.liber.app.daten.SitzungZustand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private enum class Ziel(val titel: String, val icon: ImageVector) {
    START("Start", Icons.Default.Home),
    BIBLIOTHEK("Bibliothek", Icons.AutoMirrored.Filled.List),
    SUCHEN("Suchen", Icons.Default.Search),
    VERLAUF("Verlauf", Icons.Default.DateRange),
}

/** Ohne Sitzung Anmeldung, sonst die untere Leiste mit den vier Zielen. */
@Composable
fun Navigation(sitzung: Sitzung, api: ServerApi, wiedergabe: WiedergabeVerbindung, schlaftimer: Schlaftimer) {
    // Erst nach dem ersten DataStore-Lesen entscheiden, sonst blitzt kurz die Anmeldung auf.
    val fluss = remember(sitzung) { sitzung.zustand.map { Geladen(it) } }
    val geladen by fluss.collectAsStateWithLifecycle(initialValue = null)
    val g = geladen ?: return
    // Cover aus heruntergeladenen Büchern zuerst (auch ohne Netz).
    val downloads = (LocalContext.current.applicationContext as App).downloads
    CompositionLocalProvider(LocalDownloads provides downloads) { Inhalt(g, sitzung, api, wiedergabe, schlaftimer) }
}

@Composable
private fun Inhalt(g: Geladen, sitzung: Sitzung, api: ServerApi, wiedergabe: WiedergabeVerbindung, schlaftimer: Schlaftimer) {
    if (g.zustand == null) {
        // Eigene ViewModels: nach dem Abmelden startet die Anmeldung frisch (mit der bisherigen Adresse).
        EigeneViewModels {
            val vm: AnmeldenViewModel = viewModel(factory = AnmeldenViewModel.Fabrik(api, sitzung))
            AnmeldenScreen(vm)
        }
    } else {
        Hauptansicht(api, sitzung, g.zustand.benutzer, wiedergabe, schlaftimer)
    }
}

private data class Geladen(val zustand: SitzungZustand?)

/** ViewModel-Schlüssel einer Sitzung: nach Abmelden + Anmelden gibt es neue, frisch geladene Instanzen. */
fun sitzungsSchluessel(art: String, sitzungId: String) = "$art-$sitzungId"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Hauptansicht(
    api: ServerApi,
    sitzung: Sitzung,
    benutzer: String,
    wiedergabe: WiedergabeVerbindung,
    schlaftimer: Schlaftimer,
) {
    var aktuell by rememberSaveable { mutableStateOf(Ziel.START) }
    var verlaufTab by rememberSaveable { mutableIntStateOf(0) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    // «Bearbeiten» eines Buchs: Vollbild über dem Detail; das Detail lädt beim Zurückkehren neu.
    var bearbeitenId by rememberSaveable { mutableStateOf<String?>(null) }
    // Neue Kennung je Anmeldung: rememberSaveable überlebt Drehen, aber nicht das Verlassen der Hauptansicht.
    val sitzungId = rememberSaveable { UUID.randomUUID().toString() }
    // Offener Leser: Buch-ID, Titel und Format; solange gesetzt, liegt der Leser über dem Detail.
    var leser by rememberSaveable { mutableStateOf<Triple<String, String, BuchFormat>?>(null) }
    val kontext = LocalContext.current
    val app = kontext.applicationContext as App
    // Leser öffnen fertige Downloads ohne Netz; Fortschritt geht über den lokalen Speicher.
    val publikationen = remember(api) { Publikationen(kontext, api, app.downloads) }
    val comicQuelle = remember(api) { ComicQuelle(api, app.downloads) }
    val leseEinstellungen = remember { LeseEinstellungenSpeicher(kontext) }
    val startVm: StartViewModel = viewModel(key = sitzungsSchluessel("start", sitzungId), factory = StartViewModel.Fabrik(api, app.downloads))
    // Verwaltungsrechte pro Sitzung; lädt sich beim Anlegen selbst. Die Verwaltung holt dasselbe VM über diesen Schlüssel.
    val rechteVm: RechteViewModel = viewModel(key = sitzungsSchluessel("rechte", sitzungId), factory = RechteViewModel.Fabrik(api))
    val rechte by rechteVm.rechte.collectAsStateWithLifecycle()
    var playerOffen by rememberSaveable { mutableStateOf(false) }
    var downloadsOffen by rememberSaveable { mutableStateOf(false) }
    var verwaltungOffen by rememberSaveable { mutableStateOf(false) }
    var kontoOffen by rememberSaveable { mutableStateOf(false) }
    // Offener Vorschlags-Fund (vom Start) als JSON, damit rememberSaveable ihn speichern kann.
    var fundJson by rememberSaveable { mutableStateOf<String?>(null) }
    var genresOffen by rememberSaveable { mutableStateOf(false) }
    // Nach dem Löschen eines Buchs: Listen beim nächsten Anzeigen neu laden.
    var listenNeu by rememberSaveable { mutableStateOf(false) }
    val hoerZustand by wiedergabe.zustand.collectAsStateWithLifecycle()
    // Eine laufende Wiedergabe (z. B. nach dem Wegwischen der App) sofort anzeigen.
    LaunchedEffect(Unit) { wiedergabe.verbinden() }
    // Beim ersten Abspielen ab Android 13 nach Benachrichtigungen fragen; eine Ablehnung stoppt nichts.
    var benachrichtigungGefragt by rememberSaveable { mutableStateOf(false) }
    val benachrichtigungFrage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun hoeren(id: String) {
        if (hoerZustand.buchId != id) {
            if (Build.VERSION.SDK_INT >= 33 && !benachrichtigungGefragt &&
                ContextCompat.checkSelfPermission(kontext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                benachrichtigungGefragt = true
                benachrichtigungFrage.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            wiedergabe.starten(id)
        }
        playerOffen = true
    }
    if (playerOffen) {
        BackHandler { playerOffen = false }
        EigeneViewModels {
            val pvm: PlayerViewModel = viewModel(factory = PlayerViewModel.Fabrik(wiedergabe, schlaftimer))
            PlayerScreen(pvm, api, onZurueck = { playerOffen = false })
        }
        return
    }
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
                            factory = ReadiumReaderViewModel.Fabrik(app.fortschritt, id, format, publikationen, leseEinstellungen),
                        )
                        ReadiumReaderScreen(rvm, titel, onZurueck = { leser = null })
                    } else {
                        val rvm: ComicReaderViewModel = viewModel(factory = ComicReaderViewModel.Fabrik(app.fortschritt, comicQuelle, id))
                        ComicReaderScreen(rvm, comicQuelle, id, titel, onZurueck = { leser = null })
                    }
                }
            }
            return
        }
        val bearbeiten = bearbeitenId
        if (bearbeiten == buch) {
            BackHandler { bearbeitenId = null }
            key(bearbeiten) {
                EigeneViewModels {
                    val bvm: BearbeitenViewModel = viewModel(factory = BearbeitenViewModel.Fabrik(api, bearbeiten))
                    BearbeitenScreen(
                        bvm,
                        onZurueck = { bearbeitenId = null },
                        // Titel und Autoren können sich geändert haben: auch die Listen neu laden.
                        onGespeichert = { listenNeu = true; bearbeitenId = null },
                        onRechteVeraltet = rechteVm::laden,
                    )
                }
            }
            return
        }
        BackHandler { detailId = null }
        key(buch) {
            EigeneViewModels {
                val vm: DetailViewModel = viewModel(factory = DetailViewModel.Fabrik(api, app.downloads, app.fortschritt, buch, rechte))
                // Neu geladene Rechte übernehmen; ein 403 bzw. 409 beim Cover lädt sie neu.
                LaunchedEffect(vm, rechte) { vm.rechteSetzen(rechte) }
                LaunchedEffect(vm) { vm.rechteVeraltet.collect { rechteVm.laden() } }
                DetailScreen(vm, api, onZurueck = { detailId = null }, onLesen = { d ->
                    if (lesbar(d.kurz.format)) leser = Triple(d.kurz.id, d.kurz.titel, d.kurz.format)
                }, onHoeren = { d -> hoeren(d.kurz.id) }, hoerZustand = hoerZustand, onWiedergabeStoppen = wiedergabe::stoppenUndSichern,
                    onGeloescht = { listenNeu = true; detailId = null },
                    onBuch = { listenNeu = true; detailId = it },
                    onBearbeiten = { bearbeitenId = buch },
                    onGeaendert = { listenNeu = true })
            }
        }
        return
    }
    val fundText = fundJson
    if (fundText != null) {
        val offenerFund = remember(fundText) {
            try {
                LiberJson.decodeFromString(Fund.serializer(), fundText)
            } catch (e: SerializationException) {
                null
            }
        }
        if (offenerFund == null) {
            fundJson = null
        } else {
            BackHandler { fundJson = null }
            key(fundText) {
                EigeneViewModels {
                    val fvm: FundDetailViewModel = viewModel(factory = FundDetailViewModel.Fabrik(api))
                    // «Öffnen» im Dialog «Schon in deiner Bibliothek»: Fund-Detail schliessen, Buch öffnen.
                    FundDetailScreen(offenerFund, api, fvm.anforderer, onZurueck = { fundJson = null }, onBuch = { fundJson = null; detailId = it })
                }
            }
            return
        }
    }
    if (genresOffen) {
        BackHandler { genresOffen = false }
        EigeneViewModels {
            val gvm: GenresViewModel = viewModel(factory = GenresViewModel.Fabrik(api))
            GenresScreen(gvm, onZurueck = { genresOffen = false }, onFertig = {
                genresOffen = false
                aktuell = Ziel.START
                startVm.aktualisieren()
            })
        }
        return
    }
    if (downloadsOffen) {
        // Vollbild wie der Player; ein Tipp öffnet das Detail, Zurück dort führt hierher zurück.
        BackHandler { downloadsOffen = false }
        EigeneViewModels {
            val dvm: DownloadsViewModel = viewModel(factory = DownloadsViewModel.Fabrik(app.downloads))
            DownloadsScreen(
                dvm, api, hoerZustand,
                onZurueck = { downloadsOffen = false },
                onBuch = { detailId = it },
                onWiedergabeStoppen = wiedergabe::stoppen,
            )
        }
        return
    }
    if (kontoOffen) {
        // Vollbild wie die Verwaltung; die Fähigkeiten beim Öffnen frisch holen (wie im Web).
        BackHandler { kontoOffen = false }
        LaunchedEffect(Unit) { rechteVm.oeffnen() }
        val rechteStand by rechteVm.stand.collectAsStateWithLifecycle()
        EigeneViewModels {
            val kvm: KontoViewModel = viewModel(factory = KontoViewModel.Fabrik(api, sitzung, app::abmelden))
            KontoScreen(
                kvm, rechteStand, verfuegbar = rechte.kann(Faehigkeit.KONTO),
                onZurueck = { kontoOffen = false },
                onRechteNochmals = rechteVm::oeffnen,
            )
        }
        return
    }
    if (verwaltungOffen) {
        // Vollbild wie Downloads; ein Tipp öffnet das Detail, Zurück dort führt hierher zurück.
        BackHandler { verwaltungOffen = false }
        // Beim Öffnen die Rechte frisch holen (wie im Web); ABS kann sie inzwischen geändert haben.
        LaunchedEffect(Unit) { rechteVm.oeffnen() }
        val rechteStand by rechteVm.stand.collectAsStateWithLifecycle()
        EigeneViewModels {
            val vvm: VerwaltungViewModel = viewModel(factory = VerwaltungViewModel.Fabrik(api))
            val kontenVm: KontenViewModel = viewModel(factory = KontenViewModel.Fabrik(api, benutzer))
            val ignoriertVm: IgnoriertViewModel = viewModel(factory = IgnoriertViewModel.Fabrik(api))
            // Ein 403 heisst: ABS hat ein Recht entzogen; neu geladene Rechte blenden die Knöpfe aus.
            LaunchedEffect(vvm) { vvm.rechteVeraltet.collect { rechteVm.laden() } }
            // Dazu eigene Rechte in der Benutzerverwaltung geändert.
            LaunchedEffect(kontenVm) { kontenVm.rechteVeraltet.collect { rechteVm.laden() } }
            LaunchedEffect(ignoriertVm) { ignoriertVm.rechteVeraltet.collect { rechteVm.laden() } }
            VerwaltungScreen(
                vvm, kontenVm, ignoriertVm, rechte, rechteStand, api, onZurueck = { verwaltungOffen = false }, onBuch = { detailId = it },
                onRechteNochmals = rechteVm::oeffnen,
                onRechteVeraltet = rechteVm::laden,
                datum = ::datum,
            )
        }
        return
    }
    val bibVm: BibliothekViewModel = viewModel(key = sitzungsSchluessel("bibliothek", sitzungId), factory = BibliothekViewModel.Fabrik(api))
    val sucheVm: SucheViewModel = viewModel(key = sitzungsSchluessel("suche", sitzungId), factory = SucheViewModel.Fabrik(api))
    val verlaufVm: VerlaufViewModel = viewModel(key = sitzungsSchluessel("verlauf", sitzungId), factory = VerlaufViewModel.Fabrik(api))
    val anfragenVm: AnfragenViewModel = viewModel(key = sitzungsSchluessel("anfragen", sitzungId), factory = AnfragenViewModel.Fabrik(api))
    LaunchedEffect(listenNeu) {
        if (!listenNeu) return@LaunchedEffect
        listenNeu = false
        startVm.aktualisieren()
        bibVm.aktualisieren()
        verlaufVm.aktualisieren()
        // «Meine Anfragen» lädt sich beim Anzeigen ohnehin regelmässig neu.
    }
    Scaffold(
        bottomBar = {
            Column {
                MiniPlayer(hoerZustand, api, onOeffnen = { playerOffen = true }, onAbspielenPause = wiedergabe::abspielenPause)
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
            }
        },
    ) { innen ->
        val m = Modifier.padding(innen)
        when (aktuell) {
            Ziel.START -> StartScreen(
                startVm, api,
                onSuchen = { aktuell = Ziel.SUCHEN },
                onBuch = { detailId = it.id },
                onFund = { fundJson = LiberJson.encodeToString(Fund.serializer(), it) },
                onGenres = { genresOffen = true },
                modifier = m,
            )
            Ziel.BIBLIOTHEK -> BibliothekScreen(bibVm, api, onBuch = { detailId = it.id }, modifier = m)
            Ziel.SUCHEN -> SucheScreen(sucheVm, api, onBuch = { detailId = it }, modifier = m)
            Ziel.VERLAUF -> Box(m.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    PrimaryTabRow(selectedTabIndex = verlaufTab, Modifier.padding(end = 48.dp)) {
                        listOf("Gelesen & gehört", "Meine Anfragen").forEachIndexed { i, t ->
                            Tab(selected = verlaufTab == i, onClick = { verlaufTab = i }, text = { Text(t) })
                        }
                    }
                    if (verlaufTab == 0) {
                        VerlaufScreen(verlaufVm, api, onBuch = { detailId = it })
                    } else {
                        AnfragenScreen(anfragenVm, onBuch = { detailId = it })
                    }
                }
                // Das Konto-Menü (Abmelden usw.) bleibt oben rechts darüber.
                KontoMenue(
                    onAbmelden = app::abmelden,
                    onDownloads = { downloadsOffen = true },
                    onGenres = { genresOffen = true },
                    onKonto = if (rechte.kann(Faehigkeit.KONTO)) ({ kontoOffen = true }) else null,
                    onVerwaltung = if (rechte.irgendeinRecht()) ({ verwaltungOffen = true }) else null,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }
    }
}

/**
 * Menü oben rechts: Downloads, Lieblingsgenres, Konto (nur mit eigenen Konten, sonst [onKonto] null), Verwaltung
 * (nur mit einem Recht, sonst [onVerwaltung] null) und Abmelden (auch zum Wechseln des Servers; der Server widerruft
 * dabei den Token). Die Anmeldung belegt die bisherige Adresse vor.
 */
@Composable
private fun KontoMenue(
    onAbmelden: () -> Unit,
    onDownloads: () -> Unit,
    onGenres: () -> Unit,
    onKonto: (() -> Unit)?,
    onVerwaltung: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var offen by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { offen = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "Konto")
        }
        DropdownMenu(expanded = offen, onDismissRequest = { offen = false }) {
            DropdownMenuItem(
                text = { Text("Downloads") },
                onClick = {
                    offen = false
                    onDownloads()
                },
            )
            DropdownMenuItem(
                text = { Text("Lieblingsgenres") },
                onClick = {
                    offen = false
                    onGenres()
                },
            )
            if (onKonto != null) {
                DropdownMenuItem(
                    text = { Text("Konto") },
                    onClick = {
                        offen = false
                        onKonto()
                    },
                )
            }
            if (onVerwaltung != null) {
                DropdownMenuItem(
                    text = { Text("Verwaltung") },
                    onClick = {
                        offen = false
                        onVerwaltung()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Abmelden") },
                onClick = {
                    offen = false
                    onAbmelden()
                },
            )
        }
    }
}
