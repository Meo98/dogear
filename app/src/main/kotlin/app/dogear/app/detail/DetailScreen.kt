package app.dogear.app.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.lokal.Download
import app.dogear.app.daten.lokal.DownloadZustand
import app.dogear.app.offline.LoeschenDialog
import app.dogear.app.offline.groesseText
import app.dogear.app.suche.AngeboteBlatt
import app.dogear.app.suche.VorhandenDialog
import app.dogear.app.hoeren.WiedergabeZustand
import app.dogear.app.hoeren.restzeitText
import app.dogear.app.ui.Cover
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchFormat

/** «3 h 25 min» bzw. «45 min». */
fun dauerText(sekunden: Double): String {
    val min = (sekunden / 60).toInt()
    return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
}

/** Formate, die einer der Leser öffnen kann. */
fun lesbar(format: BuchFormat): Boolean = when (format) {
    BuchFormat.EPUB, BuchFormat.PDF, BuchFormat.CBR, BuchFormat.CBZ -> true
    BuchFormat.HOERBUCH, BuchFormat.ANDERES -> false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    vm: DetailViewModel,
    api: ServerApi,
    onZurueck: () -> Unit,
    onLesen: (BuchDetail) -> Unit,
    onHoeren: (BuchDetail) -> Unit,
    hoerZustand: WiedergabeZustand,
    /** Beendet die Wiedergabe; vor dem Löschen bzw. «Von vorn» eines gerade laufenden Hörbuchs. */
    onWiedergabeStoppen: suspend () -> Unit,
    /** Buch aus der Bibliothek gelöscht: Detail schliessen und Listen neu laden. */
    onGeloescht: () -> Unit,
    /** «Öffnen» im Dialog «Schon in deiner Bibliothek» nach «Falsches Buch». */
    onBuch: (String) -> Unit,
) {
    // Zurück vom Leser: Fortschritt und Beschriftung «Weiterlesen» aktualisieren.
    LifecycleResumeEffect(Unit) { vm.aktualisieren(); onPauseOrDispose {} }
    val z by vm.zustand.collectAsStateWithLifecycle()
    val download by vm.download.collectAsStateWithLifecycle()
    val meldung by vm.meldung.collectAsStateWithLifecycle()
    val frage by vm.frage.collectAsStateWithLifecycle()
    val loescht by vm.loescht.collectAsStateWithLifecycle()
    val geloescht by vm.geloescht.collectAsStateWithLifecycle()
    val a = vm.anforderer
    val blatt by a.blatt.collectAsStateWithLifecycle()
    val anfordernd by a.anfordernd.collectAsStateWithLifecycle()
    val vorhanden by a.schonVorhanden.collectAsStateWithLifecycle()
    val anforderMeldung by a.meldung.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(meldung) {
        val m = meldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.meldungGezeigt()
    }
    LaunchedEffect(anforderMeldung) {
        val m = anforderMeldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        a.meldungGezeigt()
    }
    // Erst schliessen, wenn nach «Falsches Buch» nichts mehr offen ist: sonst bräche das Anfordern mit dem ViewModel ab.
    val fertigGeloescht = geloescht && blatt == null && anfordernd.isEmpty() && vorhanden == null && anforderMeldung == null
    LaunchedEffect(fertigGeloescht) { if (fertigGeloescht) onGeloescht() }
    val buch = (z as? Laden.Fertig)?.wert
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                },
                actions = {
                    if (buch != null && !geloescht) {
                        BuchMenue(buch.ausAnfrage, gesperrt = loescht, vm::loeschenFragen, vm::falschFragen)
                    }
                },
            )
        },
    ) { innen ->
        val m = Modifier.padding(innen)
        when (val s = z) {
            Laden.Laeuft -> LadeAnzeige(m)
            is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmals, m)
            is Laden.Fertig -> DetailInhalt(s.wert, api, download, vm, onLesen, onHoeren, hoerZustand, onWiedergabeStoppen, m)
        }
    }
    val f = frage
    if (f != null && buch != null) {
        // Läuft genau dieses Hörbuch, endet die Wiedergabe vor dem Löschen (letzte Position noch gespeichert).
        val laeuftDiesesBuch = hoerZustand.buchId == buch.kurz.id
        BuchLoeschenDialog(f, buch.kurz.titel, onBestaetigt = {
            vm.bestaetigen(vorher = { if (laeuftDiesesBuch) onWiedergabeStoppen() })
        }, onAbbrechen = vm::frageAbbrechen)
    }
    blatt?.let { AngeboteBlatt(it, a) }
    vorhanden?.let { VorhandenDialog(it, onBuch, a) }
}

/** Überlauf-Menü: aus der Bibliothek löschen; «Falsches Buch» nur, wenn es über Dogear angefordert wurde. */
@Composable
private fun BuchMenue(ausAnfrage: Boolean, gesperrt: Boolean, onLoeschen: () -> Unit, onFalsch: () -> Unit) {
    var offen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { offen = true }, enabled = !gesperrt) {
            Icon(Icons.Default.MoreVert, contentDescription = "Mehr")
        }
        DropdownMenu(expanded = offen, onDismissRequest = { offen = false }) {
            DropdownMenuItem(text = { Text("Aus Bibliothek löschen") }, onClick = { offen = false; onLoeschen() })
            if (ausAnfrage) {
                DropdownMenuItem(text = { Text("Falsches Buch … andere Version wählen") }, onClick = { offen = false; onFalsch() })
            }
        }
    }
}

@Composable
private fun BuchLoeschenDialog(frage: LoeschFrage, titel: String, onBestaetigt: () -> Unit, onAbbrechen: () -> Unit) {
    val falsch = frage == LoeschFrage.FALSCH
    AlertDialog(
        onDismissRequest = onAbbrechen,
        title = { Text(if (falsch) "Falsches Buch?" else "Buch und Dateien endgültig löschen?") },
        text = {
            Text(
                if (falsch) {
                    "«$titel» und seine Dateien werden endgültig aus der Bibliothek gelöscht. Diese Version wird dir " +
                        "nicht mehr angeboten; danach wählst du eine andere."
                } else {
                    "«$titel» verschwindet samt Dateien für alle aus der Bibliothek. Das lässt sich nicht rückgängig machen."
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onBestaetigt) { Text(if (falsch) "Löschen und andere wählen" else "Endgültig löschen") }
        },
        dismissButton = { TextButton(onClick = onAbbrechen) { Text("Abbrechen") } },
    )
}

@Composable
private fun DetailInhalt(
    d: BuchDetail,
    api: ServerApi,
    download: Download?,
    vm: DetailViewModel,
    onLesen: (BuchDetail) -> Unit,
    onHoeren: (BuchDetail) -> Unit,
    hoerZustand: WiedergabeZustand,
    onWiedergabeStoppen: suspend () -> Unit,
    modifier: Modifier,
) {
    val k = d.kurz
    val hoerbuch = k.format == BuchFormat.HOERBUCH
    val gelesen = (k.fortschritt ?: 0.0) > 0.0
    var offen by rememberSaveable { mutableStateOf(false) }
    var loeschenFrage by rememberSaveable { mutableStateOf(false) }
    // Läuft genau dieses Hörbuch, muss die Wiedergabe enden, bevor ihre Dateien oder ihr Stand wegfallen.
    val laeuftDiesesBuch = hoerZustand.buchId == k.id
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Cover(k, api, Modifier.width(200.dp))
        Text(k.titel, style = MaterialTheme.typography.headlineSmall)
        k.autor?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        k.reihe?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary) }
        val umfang = listOfNotNull(
            d.seiten?.let { "$it Seiten" },
            d.dauerSekunden?.let { dauerText(it) },
            if (gelesen) "${((k.fortschritt ?: 0.0) * 100).toInt().coerceAtLeast(1)} % gelesen" else null,
        ).joinToString(" · ")
        if (umfang.isNotEmpty()) Text(umfang, style = MaterialTheme.typography.bodyMedium)
        if (hoerbuch) {
            // Läuft genau dieses Buch, zählt die Live-Position; sonst der Stand vom Server.
            val live = hoerZustand.buchId == k.id && hoerZustand.dauer > 0
            val restSek = when {
                live -> hoerZustand.dauer - hoerZustand.sekunden
                gelesen && d.dauerSekunden != null -> d.dauerSekunden!! * (1 - (k.fortschritt ?: 0.0))
                else -> null
            }
            restSek?.let { Text(restzeitText(it), style = MaterialTheme.typography.bodyMedium) }
            Button(onClick = { onHoeren(d) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (gelesen || live) "Weiterhören" else "Anhören")
            }
        } else if (lesbar(k.format)) {
            Button(onClick = { onLesen(d) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (gelesen) "Weiterlesen" else "Lesen")
            }
        } else {
            Text("Format wird noch nicht unterstützt", style = MaterialTheme.typography.bodyMedium)
        }
        if (hoerbuch || lesbar(k.format)) {
            DownloadBereich(download, vm::herunterladen, vm::loeschen) { loeschenFrage = true }
        }
        if (gelesen && (hoerbuch || lesbar(k.format))) {
            TextButton(onClick = {
                // Stoppen und das letzte Speichern abwarten, dann erst zurücksetzen.
                vm.vonVorn(hoerbuch, vorher = { if (laeuftDiesesBuch) onWiedergabeStoppen() })
            }) { Text("Von vorn beginnen") }
        }
        d.beschreibung?.takeIf { it.isNotBlank() }?.let { text ->
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (offen) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = { offen = !offen }) { Text(if (offen) "Weniger" else "Mehr") }
        }
    }
    if (loeschenFrage) {
        LoeschenDialog(
            titel = k.titel,
            onBestaetigt = {
                loeschenFrage = false
                vm.loeschen(vorher = { if (laeuftDiesesBuch) onWiedergabeStoppen() })
            },
            onAbbrechen = { loeschenFrage = false },
        )
    }
}

/** Herunterladen, Fortschritt, Fertig und Löschen; der Zustand kommt aus der Download-Zeile. */
@Composable
private fun DownloadBereich(download: Download?, onHerunterladen: () -> Unit, onAbbrechen: () -> Unit, onLoeschen: () -> Unit) {
    when (download?.zustand) {
        null, DownloadZustand.FEHLER -> {
            OutlinedButton(onClick = onHerunterladen, modifier = Modifier.fillMaxWidth()) {
                Text(if (download == null) "Herunterladen" else "Nochmals")
            }
            download?.fehler?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
        DownloadZustand.WARTET -> {
            Text("Wartet auf Verbindung …", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onAbbrechen) { Text("Abbrechen") }
        }
        DownloadZustand.LAEDT -> {
            Text("Wird heruntergeladen … ${(download.anteil * 100).toInt()} %", style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { download.anteil.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = onAbbrechen) { Text("Abbrechen") }
        }
        DownloadZustand.FERTIG -> {
            Text("Heruntergeladen (${groesseText(download.groesse)})", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onLoeschen, modifier = Modifier.fillMaxWidth()) { Text("Löschen") }
        }
    }
}
