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
import androidx.compose.material3.Button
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
import androidx.compose.runtime.remember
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
import kotlinx.coroutines.launch
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsEintrag
import app.liber.shared.VerwaltungsRechte

/** Was beim Entfernen verloren geht (Ruling V3a); wörtlich wie im Web (EntfernenDialog.svelte). */
const val ENTFERNEN_TEXT =
    "Der Eintrag wird entfernt, die Dateien bleiben. Lesestand aller Konten, Sammlungen und Playlists zu diesem Eintrag gehen verloren."

/** Rechte wegen Netz/5xx unbekannt (wie im Web); daneben «Nochmals». */
const val RECHTE_FEHLER = "Rechte konnten nicht geladen werden"

/**
 * Vollbild-Seite «Verwaltung»: Scan, fehlende und doppelte Einträge, Titel aus Dateinamen. Jeder Abschnitt
 * nur mit seinem Recht (wie im Web); ein Tipp auf einen Eintrag öffnet das Detail.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerwaltungScreen(
    vm: VerwaltungViewModel,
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
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(meldung) {
        val m = meldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.meldungGezeigt()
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
                when (val z = zustand) {
                    Laden.Laeuft -> LadeAnzeige()
                    is Laden.Fehler -> FehlerAnzeige(z.text, nochmals = vm::nochmals)
                    is Laden.Fertig -> Listen(z.wert, rechte, api, onBuch, onEntfernen = vm::entfernenFragen, onAbgleichen = abgleich::starten)
                }
            }
        }
    }
    val f = frage
    if (f != null) {
        EntfernenDialog(f.first.buch.titel, laeuft = entfernt, onBestaetigt = vm::bestaetigen, onAbbrechen = vm::abbrechen)
    }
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

@Composable
private fun Listen(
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
    LazyColumn(Modifier.fillMaxSize()) {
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

/** Rückfrage vor dem Entfernen eines Eintrags (nur der ABS-Eintrag, nie Dateien); Texte wie im Web. */
@Composable
private fun EntfernenDialog(titel: String, laeuft: Boolean, onBestaetigt: () -> Unit, onAbbrechen: () -> Unit) {
    AlertDialog(
        onDismissRequest = onAbbrechen,
        title = { Text("Eintrag entfernen?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("«$titel»", fontWeight = FontWeight.Medium)
                Text(ENTFERNEN_TEXT)
                Text("Liegen die Dateien noch im Bibliotheksordner, erscheint der Eintrag beim nächsten Scan wieder.")
            }
        },
        confirmButton = { TextButton(onClick = onBestaetigt, enabled = !laeuft) { Text("Eintrag entfernen") } },
        dismissButton = { TextButton(onClick = onAbbrechen) { Text("Abbrechen") } },
    )
}
