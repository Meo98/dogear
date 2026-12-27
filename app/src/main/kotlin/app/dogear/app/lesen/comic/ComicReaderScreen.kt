package app.dogear.app.lesen.comic

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import kotlin.coroutines.cancellation.CancellationException

/** Tipp ins mittlere Band (30 bis 70 % der Breite) blendet Leiste und Regler ein oder aus. */
private fun istMitte(tipp: Offset, breite: Int): Boolean = tipp.x in breite * 0.3f..breite * 0.7f

@Composable
fun ComicReaderScreen(vm: ComicReaderViewModel, api: ServerApi, buchId: String, titel: String, onZurueck: () -> Unit) {
    val z by vm.zustand.collectAsStateWithLifecycle()
    // Position sichern, sobald die App in den Hintergrund geht oder der Leser schliesst.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.speichernJetzt() }
    val schliessen = { vm.speichernJetzt(); onZurueck() }
    BackHandler(onBack = schliessen)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (val s = z) {
            Laden.Laeuft -> LadeAnzeige(Modifier.fillMaxSize())
            is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmals, Modifier.fillMaxSize())
            is Laden.Fertig -> Leser(vm, api, buchId, titel, s.wert, schliessen)
        }
    }
}

@Composable
private fun Leser(vm: ComicReaderViewModel, api: ServerApi, buchId: String, titel: String, anzahl: Int, schliessen: () -> Unit) {
    val quer = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val gruppen = remember(anzahl, quer) {
        if (quer) doppelseiten(anzahl) else (0 until anzahl).map { listOf(it) }
    }
    var leiste by rememberSaveable { mutableStateOf(false) }
    val seite by vm.seite.collectAsStateWithLifecycle()
    // rememberPagerState stellt beim Neuerstellen (Drehen) den alten Index wieder her; der gehört aber
    // zur alten Gruppierung. Darum nach dem Start auf die Gruppe der gemerkten Seite springen.
    val pager = rememberPagerState(initialPage = gruppeVonSeite(gruppen, seite)) { gruppen.size }
    LaunchedEffect(pager, gruppen) {
        pager.scrollToPage(gruppeVonSeite(gruppen, vm.seite.value))
        snapshotFlow { pager.currentPage }.collect { vm.seiteGewechselt(neueSeite(gruppen, it, vm.seite.value)) }
    }
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 2) { nr ->
            val seiten = gruppen[nr]
            Row(Modifier.fillMaxSize()) {
                seiten.forEachIndexed { i, index ->
                    // In einer Doppelseite rücken die beiden Bilder an den Falz.
                    val ausrichtung = when {
                        seiten.size == 1 -> Alignment.Center
                        i == 0 -> Alignment.CenterEnd
                        else -> Alignment.CenterStart
                    }
                    SeitenBild(api, buchId, index, ausrichtung, { leiste = !leiste }, Modifier.weight(1f).fillMaxSize())
                }
            }
        }
        if (leiste) {
            Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth(), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), contentColor = MaterialTheme.colorScheme.onSurface) {
                Row(Modifier.statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = schliessen) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                    Text(titel, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Seitenregler(pager.currentPage, seite, gruppen, anzahl, Modifier.align(Alignment.BottomCenter)) { ziel ->
                vm.seiteGewechselt(neueSeite(gruppen, ziel, vm.seite.value))
                pager.requestScrollToPage(ziel)
            }
        }
    }
}

@Composable
private fun Seitenregler(aktuell: Int, seite: Int, gruppen: List<List<Int>>, anzahl: Int, modifier: Modifier, springen: (Int) -> Unit) {
    // Der Regler folgt dem Finger frei; gesprungen wird erst beim Loslassen.
    var zieht by remember { mutableStateOf(false) }
    var wert by remember { mutableFloatStateOf(aktuell.toFloat()) }
    if (!zieht) wert = aktuell.toFloat()
    // Im Ruhezustand die echte Seite zeigen (in einer Doppelseite nicht automatisch die zweite).
    val anzeige = if (zieht) gruppen[wert.toInt().coerceIn(0, gruppen.lastIndex)].last() + 1 else seite + 1
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Seite $anzeige von $anzahl", style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.CenterHorizontally))
            if (gruppen.size > 1) {
                Slider(
                    value = wert,
                    onValueChange = { zieht = true; wert = it },
                    onValueChangeFinished = { zieht = false; springen(wert.toInt().coerceIn(0, gruppen.lastIndex)) },
                    valueRange = 0f..(gruppen.size - 1).toFloat(),
                    modifier = Modifier.semantics { contentDescription = "Seitenregler" },
                )
            }
        }
    }
}

/** Eine zoombare Comic-Seite; Adresse und Anmelde-Header kommen aus der Sitzung. */
@Composable
private fun SeitenBild(api: ServerApi, buchId: String, index: Int, ausrichtung: Alignment, onMitte: () -> Unit, modifier: Modifier) {
    val kontext = LocalContext.current
    // Jeder «Nochmals»-Tipp baut eine neue Anfrage; das setzt auch den Fehler zurück.
    var versuch by remember { mutableIntStateOf(0) }
    var fehler by remember(buchId, index, versuch) { mutableStateOf(false) }
    val anfrage by produceState<ImageRequest?>(null, buchId, index, versuch) {
        value = try {
            val kopf = api.authHeader()
            ImageRequest.Builder(kontext)
                .data(api.seitenUrl(buchId, index, "gross"))
                .httpHeaders(NetworkHeaders.Builder().add(kopf.first, kopf.second).build())
                .listener(onError = { _, _ -> fehler = true })
                .build()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fehler = true
            null
        }
    }
    var breite by remember { mutableStateOf(1) }
    Box(modifier, contentAlignment = Alignment.Center) {
        val a = anfrage
        when {
            fehler -> FehlerAnzeige("Seite ${index + 1} lässt sich nicht laden", { versuch++ })
            a == null -> CircularProgressIndicator(color = Color.White)
            else -> ZoomableAsyncImage(
                model = a,
                contentDescription = "Seite ${index + 1}",
                contentScale = ContentScale.Fit,
                alignment = ausrichtung,
                onClick = { tipp -> if (istMitte(tipp, breite)) onMitte() },
                modifier = Modifier.fillMaxSize().onSizeChanged { breite = it.width },
            )
        }
    }
}
