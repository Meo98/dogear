package app.liber.app.detail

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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import app.liber.app.daten.ApiFehler
import app.liber.app.ui.coverCacheLeeren
import app.liber.app.verwaltung.AbgleichBlatt
import app.liber.app.verwaltung.absOeffnen
import app.liber.app.verwaltung.rememberAbgleichStarter
import app.liber.shared.TrefferFeld
import app.liber.app.verwaltung.absZiel
import app.liber.app.verwaltung.coverVorbereiten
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
import app.liber.app.daten.ServerApi
import app.liber.app.daten.lokal.Download
import app.liber.app.daten.lokal.DownloadZustand
import app.liber.app.offline.LoeschenDialog
import app.liber.app.offline.groesseText
import app.liber.app.suche.AngeboteBlatt
import app.liber.app.suche.VorhandenDialog
import app.liber.app.hoeren.WiedergabeZustand
import app.liber.app.hoeren.restzeitText
import app.liber.app.ui.Cover
import app.liber.app.ui.FehlerAnzeige
import app.liber.app.ui.LadeAnzeige
import app.liber.app.ui.Laden
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat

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
    /** «Bearbeiten»: öffnet das Formular als Vollbild über dem Detail. */
    onBearbeiten: () -> Unit,
    /** Metadaten übernommen: Titel und Autoren können sich geändert haben, die Listen neu laden. */
    onGeaendert: () -> Unit,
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
    val rechte by vm.rechte.collectAsStateWithLifecycle()
    val laedtHoch by vm.laedtHoch.collectAsStateWithLifecycle()
    val coverVersion by vm.coverVersion.collectAsStateWithLifecycle()
    val kontext = LocalContext.current
    // Neues Cover: erst den Bild-Cache des Buchs leeren, dann das Cover neu zusammensetzen (lädt frisch).
    // Nur remember, nicht rememberSaveable: nach einem Prozesstod beginnt coverVersion im neuen ViewModel
    // wieder bei 0; ein gespeicherter alter Stand würde den nächsten Cache-Leerlauf überspringen.
    var bildVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(coverVersion) {
        if (coverVersion == 0 || coverVersion == bildVersion) return@LaunchedEffect
        try {
            coverCacheLeeren(kontext, api.coverUrl(vm.buchId))
        } catch (e: ApiFehler) {
            // Ohne Sitzung gibt es nichts zu leeren.
        }
        bildVersion = coverVersion
    }
    // «Metadaten abgleichen»: erst den frischen Stand holen, dann das Blatt öffnen (wie im Web).
    val abgleich = rememberAbgleichStarter(api, onFehler = { m -> vm.meldungZeigen(m) }, onRechteVeraltet = vm::rechteNeuLaden)
    // Die Bildauswahl des Systems liefert auch HEIC oder grosse Fotos; coverVorbereiten wandelt sie um.
    val coverWahl = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.coverHochladen { coverVorbereiten(kontext, uri) }
    }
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
                        val ziel = absZiel(rechte.absWebUrl, buch.kurz.id)
                        BuchMenue(
                            BuchMenuePunkte(
                                bearbeiten = rechte.aendern,
                                abgleichen = rechte.aendern,
                                cover = rechte.aendern && rechte.hochladen && !rechte.coverImBuchordner,
                                abs = ziel != null,
                                loeschen = rechte.loeschen,
                                falsch = buch.ausAnfrage,
                            ),
                            gesperrt = loescht,
                            coverGesperrt = laedtHoch,
                            onBearbeiten = onBearbeiten,
                            onAbgleichen = { abgleich.starten(buch.kurz) },
                            onCover = { coverWahl.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            onAbs = { if (ziel != null) absOeffnen(kontext, ziel) },
                            onLoeschen = vm::loeschenFragen,
                            onFalsch = vm::falschFragen,
                        )
                    }
                },
            )
        },
    ) { innen ->
        val m = Modifier.padding(innen)
        when (val s = z) {
            Laden.Laeuft -> LadeAnzeige(m)
            is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmals, m)
            is Laden.Fertig -> DetailInhalt(s.wert, api, download, vm, onLesen, onHoeren, hoerZustand, onWiedergabeStoppen, bildVersion, m)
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
    abgleich.offen?.let { start ->
        AbgleichBlatt(
            start,
            api,
            rechte,
            onSchliessen = abgleich::schliessen,
            onFertig = { felder ->
                abgleich.schliessen()
                vm.abgeglichen(cover = TrefferFeld.COVER in felder)
                onGeaendert()
            },
            onRechteVeraltet = vm::rechteNeuLaden,
        )
    }
    vorhanden?.let { VorhandenDialog(it, onBuch, a) }
}

/** Welche Punkte das Überlauf-Menü zeigt; nach den Verwaltungsrechten wie im Web. */
private data class BuchMenuePunkte(
    val bearbeiten: Boolean,
    val abgleichen: Boolean,
    val cover: Boolean,
    val abs: Boolean,
    val loeschen: Boolean,
    /** «Falsches Buch» nur, wenn es über Liber angefordert wurde. */
    val falsch: Boolean,
) {
    val irgendeiner get() = bearbeiten || abgleichen || cover || abs || loeschen || falsch
}

/** Überlauf-Menü: Bearbeiten, Metadaten abgleichen, Cover ändern, In Audiobookshelf öffnen, Aus Bibliothek löschen, Falsches Buch. */
@Composable
private fun BuchMenue(
    punkte: BuchMenuePunkte,
    gesperrt: Boolean,
    coverGesperrt: Boolean,
    onBearbeiten: () -> Unit,
    onAbgleichen: () -> Unit,
    onCover: () -> Unit,
    onAbs: () -> Unit,
    onLoeschen: () -> Unit,
    onFalsch: () -> Unit,
) {
    if (!punkte.irgendeiner) return
    var offen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { offen = true }, enabled = !gesperrt) {
            Icon(Icons.Default.MoreVert, contentDescription = "Weitere Optionen")
        }
        DropdownMenu(expanded = offen, onDismissRequest = { offen = false }) {
            if (punkte.bearbeiten) {
                DropdownMenuItem(text = { Text("Bearbeiten") }, onClick = { offen = false; onBearbeiten() })
            }
            if (punkte.abgleichen) {
                DropdownMenuItem(text = { Text("Metadaten abgleichen") }, onClick = { offen = false; onAbgleichen() })
            }
            if (punkte.cover) {
                DropdownMenuItem(
                    text = { Text(if (coverGesperrt) "Cover wird hochgeladen …" else "Cover ändern") },
                    enabled = !coverGesperrt,
                    onClick = { offen = false; onCover() },
                )
            }
            if (punkte.abs) {
                DropdownMenuItem(text = { Text("In Audiobookshelf öffnen") }, onClick = { offen = false; onAbs() })
            }
            if (punkte.loeschen) {
                DropdownMenuItem(text = { Text("Aus Bibliothek löschen") }, onClick = { offen = false; onLoeschen() })
            }
            if (punkte.falsch) {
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
    /** Zählt neue Cover; ein Wechsel setzt das Cover neu zusammen (nach dem Leeren des Caches). */
    bildVersion: Int,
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
        key(bildVersion) { Cover(k, api, Modifier.width(200.dp)) }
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
