package app.liber.app.verwaltung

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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.liber.app.daten.ServerApi
import app.liber.app.ui.Cover
import app.liber.app.ui.FehlerAnzeige
import app.liber.app.ui.LadeAnzeige
import app.liber.app.ui.Laden
import app.liber.shared.BuchKurz
import app.liber.shared.EntfernGrund
import app.liber.shared.Faehigkeit
import app.liber.shared.IgnoriertInfo
import app.liber.shared.KontoInfo
import kotlinx.coroutines.launch
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsEintrag
import app.liber.shared.VerwaltungsRechte

/** Was beim Entfernen verloren geht (Ruling V3a); wörtlich wie im Web (EntfernenDialog.svelte). */
const val ENTFERNEN_TEXT =
    "Der Eintrag wird entfernt, die Dateien bleiben. Lesestand aller Konten, Sammlungen und Playlists zu diesem Eintrag gehen verloren."

/** Eigene Konten: `fortschritt` hängt mit ON DELETE CASCADE an `buch`, der Lesestand aller Konten geht mit (wie im Web). */
const val ENTFERNEN_TEXT_EIGEN =
    "Der Eintrag verschwindet aus der Bibliothek, die Dateien bleiben. Der Lesestand aller Konten zu diesem Eintrag geht verloren."

/** Zweiter Absatz unter eigenen Konten (Ignorierliste, Entscheid 15); wörtlich wie im Web. */
const val IGNORIERT_EIGEN =
    "Er kommt auf die Ignorierliste und erscheint beim Scan nicht wieder, solange die Datei dieselbe bleibt. Unter «Ignoriert» lässt er sich zurücknehmen."

/** Rechte wegen Netz/5xx unbekannt (wie im Web); daneben «Nochmals». */
const val RECHTE_FEHLER = "Rechte konnten nicht geladen werden"

/**
 * Vollbild-Seite «Verwaltung»: Scan, fehlende und doppelte Einträge, Titel aus Dateinamen; unter eigenen Konten dazu
 * «Ignoriert» und «Konten» (nur wenn der Server die Fähigkeit meldet). Jeder Abschnitt nur mit seinem Recht (wie im
 * Web); ein Tipp auf einen Eintrag öffnet das Detail.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerwaltungScreen(
    vm: VerwaltungViewModel,
    kontenVm: KontenViewModel,
    ignoriertVm: IgnoriertViewModel,
    rechte: VerwaltungsRechte,
    /** Erst mit [RechteStand.DA] gibt es Liste oder «Keine Berechtigung» (wie `rechteDa` im Web). */
    rechteStand: RechteStand,
    api: ServerApi,
    onZurueck: () -> Unit,
    onBuch: (String) -> Unit,
    /** Rechte nach einem Ladefehler nochmals holen. */
    onRechteNochmals: () -> Unit,
    /** Ein 403 beim Abgleich: ABS hat ein Recht entzogen, die Rechte neu laden. */
    onRechteVeraltet: () -> Unit,
    /** Datum für «seit …» (TT.MM.JJJJ). */
    datum: (Long) -> String,
) {
    val zustand by vm.zustand.collectAsStateWithLifecycle()
    val meldung by vm.meldung.collectAsStateWithLifecycle()
    val frage by vm.frage.collectAsStateWithLifecycle()
    val scannt by vm.scannt.collectAsStateWithLifecycle()
    val entfernt by vm.entfernt.collectAsStateWithLifecycle()
    val scanGestartet by vm.scanGestartet.collectAsStateWithLifecycle()
    val hatRecht = rechteStand == RechteStand.DA && rechte.irgendeinRecht()
    // Die Übersicht erst laden, wenn die Rechte da sind und eines erlauben.
    LaunchedEffect(hatRecht) { if (hatRecht) vm.starten() }
    // Konten und Ignoriert nur mit Recht und Fähigkeit; vorher kein Aufruf.
    LaunchedEffect(rechteStand, rechte) {
        if (rechteStand == RechteStand.DA) {
            kontenVm.starten(rechte)
            ignoriertVm.starten(rechte)
        }
    }
    // Jede neu geladene Übersicht (nach Entfernen, Scan, «Neu laden»): die Ignorierliste ebenfalls, ein entfernter
    // Eintrag steht jetzt dort. Die erste Übersicht nicht, die Liste lädt dann ohnehin.
    var letzteUebersicht by remember { mutableStateOf<VerwaltungUebersicht?>(null) }
    LaunchedEffect(zustand) {
        val u = (zustand as? Laden.Fertig)?.wert ?: return@LaunchedEffect
        if (letzteUebersicht != null && letzteUebersicht !== u) ignoriertVm.neuLaden()
        letzteUebersicht = u
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(meldung) {
        val m = meldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.meldungGezeigt()
    }
    val kontenMeldung by kontenVm.meldung.collectAsStateWithLifecycle()
    LaunchedEffect(kontenMeldung) {
        val m = kontenMeldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        kontenVm.meldungGezeigt()
    }
    val ignoriert by ignoriertVm.liste.collectAsStateWithLifecycle()
    val ignoriertLaeuft by ignoriertVm.laeuft.collectAsStateWithLifecycle()
    val konten = KontenStand(
        kontenVm.konten.collectAsStateWithLifecycle().value,
        kontenVm.fehler.collectAsStateWithLifecycle().value,
        kontenVm.laeuft.collectAsStateWithLifecycle().value,
        kontenVm.neu.collectAsStateWithLifecycle().value,
        kontenVm.legtAn.collectAsStateWithLifecycle().value,
    )
    val ignoriertMeldung by ignoriertVm.meldung.collectAsStateWithLifecycle()
    LaunchedEffect(ignoriertMeldung) {
        val m = ignoriertMeldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        ignoriertVm.meldungGezeigt()
    }
    val scope = rememberCoroutineScope()
    // «Abgleichen» bei Titeln aus Dateinamen: erst den frischen Stand holen, dann das Blatt (wie im Web).
    val abgleich = rememberAbgleichStarter(
        api,
        onFehler = { m -> scope.launch { snackbar.showSnackbar(m) } },
        onRechteVeraltet = onRechteVeraltet,
    )
    val kontext = LocalContext.current
    val absLink = absZiel(rechte.absWebUrl, null)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Verwaltung") },
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                },
                actions = {
                    if (absLink != null) {
                        TextButton(onClick = { absOeffnen(kontext, absLink) }) { Text("In Audiobookshelf öffnen") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { innen ->
        Column(Modifier.padding(innen).fillMaxSize()) {
            when (rechteStand) {
                RechteStand.LAEDT -> {
                    LadeAnzeige()
                    return@Column
                }
                RechteStand.FEHLER -> {
                    FehlerAnzeige(RECHTE_FEHLER, nochmals = onRechteNochmals)
                    return@Column
                }
                RechteStand.DA -> Unit
            }
            if (!rechte.irgendeinRecht()) {
                Text(
                    "Keine Berechtigung",
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(16.dp),
                )
                return@Column
            }
            if (rechte.admin) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Ueberschrift("Bibliothek scannen")
                    Button(onClick = vm::scannen, enabled = !scannt) { Text("Jetzt scannen") }
                    if (scanGestartet) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(SCAN_LAEUFT, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = vm::nochmals) { Text("Neu laden") }
                        }
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize()) {
                    when (val z = zustand) {
                        Laden.Laeuft -> item(key = "laedt") { LadeAnzeige(Modifier.padding(24.dp)) }
                        is Laden.Fehler -> item(key = "fehler") { FehlerAnzeige(z.text, nochmals = vm::nochmals) }
                        is Laden.Fertig -> listen(z.wert, rechte, api, onBuch, onEntfernen = vm::entfernenFragen, onAbgleichen = abgleich::starten)
                    }
                    if (rechte.zeigtIgnoriert()) ignoriertAbschnitt(ignoriert, ignoriertLaeuft, ignoriertVm, datum)
                    if (rechte.zeigtKonten()) kontenAbschnitt(konten, kontenVm, datum)
                }
            }
        }
    }
    val f = frage
    if (f != null) {
        EntfernenDialog(
            f.first.buch.titel,
            eigen = rechte.kann(Faehigkeit.IGNORIERLISTE),
            laeuft = entfernt,
            onBestaetigt = vm::bestaetigen,
            onAbbrechen = vm::abbrechen,
        )
    }
    KontenDialoge(kontenVm)
    abgleich.offen?.let { start ->
        AbgleichBlatt(
            start,
            api,
            rechte,
            onSchliessen = abgleich::schliessen,
            onFertig = {
                abgleich.schliessen()
                scope.launch { snackbar.showSnackbar(UEBERNOMMEN) }
                // Der Titel sieht jetzt wohl gut aus: Liste neu laden.
                vm.nochmals()
            },
            onRechteVeraltet = onRechteVeraltet,
        )
    }
}

private fun LazyListScope.listen(
    u: VerwaltungUebersicht,
    rechte: VerwaltungsRechte,
    api: ServerApi,
    onBuch: (String) -> Unit,
    onEntfernen: (VerwaltungsEintrag, EntfernGrund) -> Unit,
    onAbgleichen: (BuchKurz) -> Unit,
) {
    val zeigtEntfernbare = rechte.admin || rechte.loeschen
    val zeigtDateinamen = rechte.admin || rechte.aendern
    // Entfernen nur mit dem Löschrecht (admin allein reicht wie im Web nicht für den Knopf).
    val entfernen: ((VerwaltungsEintrag, EntfernGrund) -> Unit)? = if (rechte.loeschen) onEntfernen else null
    if (zeigtEntfernbare) {
        abschnitt("Fehlende Einträge")
        if (u.fehlend.isEmpty()) {
            leer("Keine fehlenden Einträge")
        } else {
            items(u.fehlend, key = { "f-" + it.buch.id }) { e -> Zeile(e, EntfernGrund.FEHLT, api, onBuch, entfernen) }
        }
        abschnitt("Doppelte Einträge")
        if (u.doppelt.isEmpty()) {
            leer("Keine doppelten Einträge")
        } else {
            // Schlüssel: erste Buch-ID der Gruppe (wie im Web), damit nach dem Entfernen keine Gruppe
            // den Platz (und Zustand) einer anderen erbt.
            u.doppelt.filter { it.isNotEmpty() }.forEachIndexed { i, gruppe ->
                val g = gruppe.first().buch.id
                if (i > 0) item(key = "trenner-$g") { HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                items(gruppe, key = { "d-$g-" + it.buch.id }) { e -> Zeile(e, EntfernGrund.DOPPELT, api, onBuch, entfernen) }
            }
        }
    }
    if (zeigtDateinamen) {
        abschnitt("Titel aus Dateinamen")
        if (u.dateinamenTitel.isEmpty()) {
            leer("Alle Titel sehen gut aus")
        } else {
            // «Abgleichen» nur mit dem Änderungsrecht (admin allein reicht wie im Web nicht).
            val abgleichen = if (rechte.aendern) onAbgleichen else null
            items(u.dateinamenTitel, key = { "t-" + it.buch.id }) { e -> Zeile(e, null, api, onBuch, null, abgleichen) }
        }
    }
}

private fun LazyListScope.abschnitt(titel: String) {
    item(key = "kopf-$titel") {
        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) { Ueberschrift(titel) }
    }
}

private fun LazyListScope.leer(text: String) {
    item(key = "leer-$text") {
        Text(text, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
}

@Composable
private fun Ueberschrift(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
}

@Composable
private fun Zeile(
    e: VerwaltungsEintrag,
    grund: EntfernGrund?,
    api: ServerApi,
    onBuch: (String) -> Unit,
    onEntfernen: ((VerwaltungsEintrag, EntfernGrund) -> Unit)?,
    onAbgleichen: ((BuchKurz) -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onBuch(e.buch.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Cover(e.buch, api, Modifier.width(48.dp))
        Column(Modifier.weight(1f)) {
            Text(e.buch.titel, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            e.buch.autor?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text(e.pfad, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        if (grund != null && onEntfernen != null) {
            TextButton(onClick = { onEntfernen(e, grund) }) { Text("Eintrag entfernen") }
        } else if (grund == null && onAbgleichen != null) {
            TextButton(onClick = { onAbgleichen(e.buch) }) { Text("Abgleichen") }
        }
    }
}

/**
 * Rückfrage vor dem Entfernen eines Eintrags (nur der Eintrag, nie Dateien); Texte wie im Web. Unter ABS entfernt
 * ABS den Eintrag; unter eigenen Konten ([eigen], Fähigkeit `ignorierliste`) löscht Liber die Zeile samt Lesestand
 * und setzt sie auf die Ignorierliste (Entscheid 15).
 */
@Composable
private fun EntfernenDialog(titel: String, eigen: Boolean, laeuft: Boolean, onBestaetigt: () -> Unit, onAbbrechen: () -> Unit) {
    AlertDialog(
        onDismissRequest = onAbbrechen,
        title = { Text("Eintrag entfernen?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("«$titel»", fontWeight = FontWeight.Medium)
                if (eigen) {
                    Text(ENTFERNEN_TEXT_EIGEN)
                    Text(IGNORIERT_EIGEN)
                } else {
                    Text(ENTFERNEN_TEXT)
                    Text("Liegen die Dateien noch im Bibliotheksordner, erscheint der Eintrag beim nächsten Scan wieder.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onBestaetigt, enabled = !laeuft) { Text("Eintrag entfernen") } },
        dismissButton = { TextButton(onClick = onAbbrechen) { Text("Abbrechen") } },
    )
}

/** Gesammelter Zustand des Abschnitts «Konten» (für die Lazy-Liste ausserhalb der Komposition gelesen). */
private data class KontenStand(
    val konten: Laden<List<KontoInfo>>,
    val fehler: String?,
    val laeuft: Set<String>,
    val neu: NeuesKonto,
    val legtAn: Boolean,
)

/** «Ignoriert» wie `Ignoriert.svelte`: Einträge mit «Zurücknehmen». */
private fun LazyListScope.ignoriertAbschnitt(
    liste: Laden<List<IgnoriertInfo>>,
    laeuft: Set<Long>,
    vm: IgnoriertViewModel,
    datum: (Long) -> String,
) {
    abschnitt("Ignoriert")
    leer("Entfernte Einträge, die der Scan übergeht, solange die Datei dieselbe bleibt.")
    when (liste) {
        Laden.Laeuft -> item(key = "ign-laedt") { LadeAnzeige(Modifier.padding(16.dp)) }
        is Laden.Fehler -> item(key = "ign-fehler") { FehlerAnzeige(liste.text, nochmals = vm::nochmals) }
        is Laden.Fertig -> if (liste.wert.isEmpty()) {
            leer("Keine ignorierten Einträge")
        } else {
            items(liste.wert, key = { "i-" + it.id }) { e ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(e.titel ?: e.pfad, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        if (e.titel != null) {
                            Text(e.pfad, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                        Text(ignoriertAngaben(e, datum), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    TextButton(onClick = { vm.zuruecknehmen(e) }, enabled = e.id !in laeuft) { Text("Zurücknehmen") }
                }
            }
        }
    }
}

/** Die vier Rechte in der Reihenfolge des Webs. */
private val RECHTE_FELDER = listOf(KontoFeld.ADMIN, KontoFeld.AENDERN, KontoFeld.LOESCHEN, KontoFeld.HOCHLADEN)

/**
 * «Konten» wie `Konten.svelte`: Liste mit Schaltern (zeigen den Serverstand), Passwort setzen, löschen; dazu
 * «Konto anlegen». Das eigene Konto («Du») hat weder «Aktiv» noch «Konto löschen».
 */
@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.kontenAbschnitt(k: KontenStand, vm: KontenViewModel, datum: (Long) -> String) {
    abschnitt("Konten")
    k.fehler?.let { f ->
        item(key = "konten-fehler") {
            Text(f, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
    }
    when (val l = k.konten) {
        Laden.Laeuft -> item(key = "konten-laedt") { LadeAnzeige(Modifier.padding(16.dp)) }
        is Laden.Fehler -> item(key = "konten-ladefehler") { FehlerAnzeige(l.text, nochmals = vm::laden) }
        is Laden.Fertig -> items(l.wert, key = { "k-" + it.id }) { konto ->
            val ich = vm.istIch(konto)
            val gesperrt = konto.id in k.laeuft
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                    Text(konto.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    if (ich) Text("Du", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    if (!konto.aktiv) Text("Gesperrt", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
                Text(
                    "Seit ${datum(konto.erstellt)}" + (konto.zuletztGesehen?.let { ", zuletzt gesehen ${datum(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
                FlowRow {
                    val felder = if (ich) RECHTE_FELDER else RECHTE_FELDER + KontoFeld.AKTIV
                    felder.forEach { f ->
                        Haekchen(f.titel, f.von(konto), enabled = !gesperrt) { vm.umschalten(konto, f, it) }
                    }
                }
                FlowRow {
                    TextButton(onClick = { vm.passwortFragen(konto) }) { Text("Passwort setzen") }
                    if (!ich) TextButton(onClick = { vm.loeschenFragen(konto) }) { Text("Konto löschen") }
                }
            }
        }
    }
    item(key = "konto-anlegen") {
        val n = k.neu
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Konto anlegen", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            OutlinedTextField(
                value = n.name,
                onValueChange = { vm.neu(n.copy(name = it.take(64))) },
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = n.passwort,
                onValueChange = { vm.neu(n.copy(passwort = it)) },
                label = { Text("Passwort") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow {
                Haekchen("Admin", n.admin) { vm.neu(n.copy(admin = it)) }
                Haekchen("Ändern", n.aendern) { vm.neu(n.copy(aendern = it)) }
                Haekchen("Löschen", n.loeschen) { vm.neu(n.copy(loeschen = it)) }
                Haekchen("Hochladen", n.hochladen) { vm.neu(n.copy(hochladen = it)) }
            }
            Button(
                onClick = vm::anlegen,
                enabled = !k.legtAn && n.name.isNotBlank() && n.passwort.isNotEmpty(),
            ) { Text("Anlegen") }
        }
    }
}

@Composable
private fun Haekchen(titel: String, an: Boolean, enabled: Boolean = true, onAendern: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = an, onCheckedChange = onAendern, enabled = enabled)
        Text(titel, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Rückfragen der Benutzerverwaltung: Konto löschen, eigene Admin-Rechte abgeben, Passwort setzen (Texte wie im Web). */
@Composable
private fun KontenDialoge(vm: KontenViewModel) {
    val loeschen by vm.loeschen.collectAsStateWithLifecycle()
    val loeschtGerade by vm.loeschtGerade.collectAsStateWithLifecycle()
    val abgeben by vm.abgeben.collectAsStateWithLifecycle()
    val passwort by vm.passwortSetzen.collectAsStateWithLifecycle()
    loeschen?.let { k ->
        AlertDialog(
            onDismissRequest = vm::loeschenAbbrechen,
            title = { Text("Konto löschen?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("«${k.name}»", fontWeight = FontWeight.Medium)
                    Text("Das Konto wird gelöscht, samt Lesestand, Anfragen und angemeldeten Geräten. Die Bücher bleiben.")
                }
            },
            confirmButton = { TextButton(onClick = vm::loeschenBestaetigt, enabled = !loeschtGerade) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = vm::loeschenAbbrechen) { Text("Abbrechen") } },
        )
    }
    if (abgeben != null) {
        AlertDialog(
            onDismissRequest = vm::abgebenAbbrechen,
            title = { Text("Eigene Admin-Rechte abgeben?") },
            text = { Text("Du verlierst sofort den Zugang zur Benutzerverwaltung und zum Scan. Zurückgeben kann es nur ein anderer Admin.") },
            confirmButton = { TextButton(onClick = vm::abgebenBestaetigt) { Text("Abgeben") } },
            dismissButton = { TextButton(onClick = vm::abgebenAbbrechen) { Text("Abbrechen") } },
        )
    }
    passwort?.let { d ->
        AlertDialog(
            onDismissRequest = vm::passwortAbbrechen,
            title = { Text("Passwort setzen") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Neues Passwort für «${d.konto.name}». Das Konto wird dabei auf allen Geräten abgemeldet.")
                    OutlinedTextField(
                        value = d.passwort,
                        onValueChange = vm::passwortEingabe,
                        label = { Text("Neues Passwort") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    d.fehler?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = vm::passwortSetzenBestaetigt, enabled = !d.laeuft && d.passwort.isNotEmpty()) { Text("Setzen") }
            },
            dismissButton = { TextButton(onClick = vm::passwortAbbrechen) { Text("Abbrechen") } },
        )
    }
}

