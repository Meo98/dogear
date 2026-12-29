package app.liber.app.verwaltung

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.ui.EigeneViewModels
import app.liber.app.ui.Laden
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import app.liber.shared.METADATEN_ANBIETER
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.VerwaltungsRechte
import coil3.compose.SubcomposeAsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.coroutines.cancellation.CancellationException

/** Buch und `stand` (ABS-`updatedAt`) des offenen Blatts. */
@Serializable
data class AbgleichStart(val buch: BuchKurz, val stand: Long)

/** Für den gespeicherten Zustand (Drehen, Prozesstod): als JSON-Text. */
internal fun abgleichStartText(start: AbgleichStart): String = LiberJson.encodeToString(AbgleichStart.serializer(), start)

/** Gegenstück zu [abgleichStartText]; ein unlesbarer Text heisst «Blatt zu». */
internal fun abgleichStartAusText(text: String): AbgleichStart? = try {
    LiberJson.decodeFromString(AbgleichStart.serializer(), text)
} catch (e: SerializationException) {
    null
} catch (e: IllegalArgumentException) {
    null
}

private val AbgleichStartSaver = Saver<AbgleichStart?, String>(
    save = { it?.let(::abgleichStartText) },
    restore = { abgleichStartAusText(it) },
)

/**
 * Öffnet das Abgleich-Blatt wie `abgleichStarten` im Web: holt erst den aktuellen `stand`, dann ist [offen]
 * gesetzt. Weitere Tipps während des Ladens (Doppeltipp) tun nichts; ein Fehler geht an `onFehler`, das Blatt
 * bleibt zu. Verlässt man den Bildschirm während des Ladens, endet der Scope und es öffnet sich nichts.
 */
@Stable
class AbgleichStarter internal constructor(
    private val api: ServerApi,
    private val scope: CoroutineScope,
    private val onFehler: () -> (String) -> Unit,
    private val onRechteVeraltet: () -> () -> Unit,
    /** Gespeicherter Zustand: das offene Blatt übersteht Drehen und Prozesstod. */
    private val offenZustand: MutableState<AbgleichStart?>,
) {
    var offen by offenZustand
        private set

    private var startet = false

    fun starten(buch: BuchKurz) {
        if (startet || offen != null) return
        startet = true
        scope.launch {
            try {
                offen = AbgleichStart(buch, api.metadaten(buch.id).stand)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFehler) {
                onFehler()(aktionsFehlerText(e, "Laden fehlgeschlagen") { onRechteVeraltet()() })
            } finally {
                startet = false
            }
        }
    }

    fun schliessen() { offen = null }
}

@Composable
fun rememberAbgleichStarter(api: ServerApi, onFehler: (String) -> Unit, onRechteVeraltet: () -> Unit): AbgleichStarter {
    val scope = rememberCoroutineScope()
    val fehler by rememberUpdatedState(onFehler)
    val veraltet by rememberUpdatedState(onRechteVeraltet)
    val offen = rememberSaveable(stateSaver = AbgleichStartSaver) { mutableStateOf(null) }
    return remember(api, scope, offen) { AbgleichStarter(api, scope, { fehler }, { veraltet }, offen) }
}

/**
 * Blatt «Metadaten abgleichen» wie `AbgleichBlatt.svelte`: Suchfelder und Anbieter oben, darunter die Treffer
 * mit Vorschau, Angaben und Häkchen je Feld. Vorschaubilder nur über die Server-Route ([ServerApi.trefferCoverUrl]).
 * Ein ViewModel je Öffnung; nach dem Übernehmen kommt `onFertig` mit den übernommenen Feldern.
 */
@Composable
fun AbgleichBlatt(
    start: AbgleichStart,
    api: ServerApi,
    rechte: VerwaltungsRechte,
    onSchliessen: () -> Unit,
    onFertig: (List<TrefferFeld>) -> Unit,
    onRechteVeraltet: () -> Unit,
) {
    key(start) {
        EigeneViewModels {
            // Fester Schlüssel je Buch und Stand: nach dem Drehen findet das Blatt sein ViewModel wieder.
            val vm: AbgleichViewModel = viewModel(
                key = "abgleich-${start.buch.id}-${start.stand}",
                factory = AbgleichViewModel.Fabrik(api, start.buch, start.stand, rechte),
            )
            LaunchedEffect(vm, rechte) { vm.rechteSetzen(rechte) }
            val veraltet by rememberUpdatedState(onRechteVeraltet)
            LaunchedEffect(vm) { vm.rechteVeraltet.collect { veraltet() } }
            val fertig by vm.fertig.collectAsStateWithLifecycle()
            LaunchedEffect(fertig) { if (fertig) onFertig(vm.uebernommen) }
            AbgleichInhalt(vm, api, onSchliessen)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AbgleichInhalt(vm: AbgleichViewModel, api: ServerApi, onSchliessen: () -> Unit) {
    val titel by vm.titel.collectAsStateWithLifecycle()
    val autor by vm.autor.collectAsStateWithLifecycle()
    val anbieter by vm.anbieter.collectAsStateWithLifecycle()
    val treffer by vm.treffer.collectAsStateWithLifecycle()
    val fehler by vm.fehler.collectAsStateWithLifecycle()
    val veraltet by vm.veraltet.collectAsStateWithLifecycle()
    val laedtStand by vm.laedtStand.collectAsStateWithLifecycle()
    val uebernimmt by vm.uebernimmt.collectAsStateWithLifecycle()
    val coverSichtbar by vm.coverSichtbar.collectAsStateWithLifecycle()
    // Häkchen neu lesen, wenn sie sich ändern.
    val wahl by vm.wahl.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onSchliessen, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "kopf") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Metadaten abgleichen", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = titel,
                        onValueChange = { vm.titel.value = it.take(MAX_TITEL) },
                        label = { Text("Titel") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = autor,
                        onValueChange = { vm.autor.value = it.take(MAX_TITEL) },
                        label = { Text("Autor") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { if (titel.isNotBlank()) vm.suchen() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(onClick = vm::suchen, enabled = titel.isNotBlank()) { Text("Suchen") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        METADATEN_ANBIETER.forEach { a ->
                            FilterChip(anbieter == a, { vm.anbieterWaehlen(a) }, { Text(ANBIETER_NAME[a] ?: a) })
                        }
                    }
                    fehler?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    if (veraltet) {
                        TextButton(onClick = vm::neuLaden, enabled = !laedtStand) { Text("Neu laden") }
                    }
                }
            }
            when (val t = treffer) {
                null -> Unit
                Laden.Laeuft -> item(key = "laedt") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                is Laden.Fehler -> item(key = "fehler") {
                    Column {
                        Text(t.text, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = vm::suchen) { Text("Nochmals") }
                    }
                }
                is Laden.Fertig -> if (t.wert.isEmpty()) {
                    item(key = "leer") {
                        Text(
                            vm.keineTrefferText(),
                            color = MaterialTheme.colorScheme.secondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                        )
                    }
                } else {
                    items(t.wert, key = { it.trefferId }) { tr ->
                        // `wahl` gelesen, damit die Zeile bei jedem Häkchen neu zusammengesetzt wird.
                        val gewaehlt = remember(wahl, coverSichtbar, tr) { vm.gewaehlt(tr) }
                        TrefferZeile(
                            tr,
                            api,
                            gewaehlt = gewaehlt,
                            coverSichtbar = coverSichtbar,
                            nurVorschau = vm.nurVorschau(tr),
                            erlaubt = { vm.erlaubt(tr, it) },
                            onUmschalten = { f, an -> vm.umschalten(tr, f, an) },
                            gesperrt = uebernimmt || laedtStand,
                            onUebernehmen = { vm.uebernehmen(tr.trefferId, gewaehlt) },
                        )
                    }
                }
            }
            item(key = "fuss") {
                Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onSchliessen) { Text("Schliessen") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrefferZeile(
    t: Treffer,
    api: ServerApi,
    gewaehlt: List<TrefferFeld>,
    coverSichtbar: Boolean,
    /** iTunes unter Libers eigenen Anbietern: statt des Häkchens «Cover» ein Hinweis (wie im Web). */
    nurVorschau: Boolean,
    erlaubt: (TrefferFeld) -> Boolean,
    onUmschalten: (TrefferFeld, Boolean) -> Unit,
    gesperrt: Boolean,
    onUebernehmen: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TrefferVorschau(t, api, Modifier.width(64.dp))
            Column(Modifier.weight(1f)) {
                Text(t.titel, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                val klein = listOfNotNull(
                    t.untertitel,
                    t.autoren,
                    t.jahr,
                    listOfNotNull(t.reihe, t.reihenNummer).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { null },
                )
                klein.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
            }
        }
        // Der Server liefert die Beschreibung schon als Klartext; die ersten drei Zeilen.
        t.beschreibung?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ABGLEICH_FELDER.forEach { (f, name) ->
                if (f == TrefferFeld.COVER && coverSichtbar && nurVorschau) {
                    Text(
                        "iTunes-Cover nur als Vorschau",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.align(Alignment.CenterVertically).padding(horizontal = 12.dp),
                    )
                } else if (f != TrefferFeld.COVER || coverSichtbar) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = f in gewaehlt,
                            onCheckedChange = { onUmschalten(f, it) },
                            enabled = erlaubt(f),
                        )
                        Text(name, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(onClick = onUebernehmen, enabled = gewaehlt.isNotEmpty() && !gesperrt) { Text("Übernehmen") }
        }
        HorizontalDivider()
    }
}

/** Vorschau eines Treffer-Covers über die Server-Route (mit Anmelde-Header); ohne Bild oder bei Fehler «Keine Vorschau». */
@Composable
private fun TrefferVorschau(t: Treffer, api: ServerApi, modifier: Modifier) {
    val kontext = LocalContext.current
    val anfrage by produceState<ImageRequest?>(null, t.trefferId, t.hatCover) {
        value = if (!t.hatCover) null else try {
            val (name, wert) = api.authHeader()
            ImageRequest.Builder(kontext)
                .data(api.trefferCoverUrl(t.trefferId))
                .httpHeaders(NetworkHeaders.Builder().add(name, wert).build())
                .build()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFehler) {
            null
        }
    }
    Box(
        modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val keine: @Composable () -> Unit = {
            Text(
                "Keine Vorschau",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(4.dp),
            )
        }
        val a = anfrage
        if (a == null) {
            keine()
        } else {
            SubcomposeAsyncImage(
                model = a,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                error = { keine() },
            )
        }
    }
}
