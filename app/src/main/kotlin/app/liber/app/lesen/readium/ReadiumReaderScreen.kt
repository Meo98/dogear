package app.liber.app.lesen.readium

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentFactory
import androidx.fragment.compose.AndroidFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.liber.app.ui.FehlerAnzeige
import app.liber.app.ui.LadeAnzeige
import app.liber.app.ui.Laden
import app.liber.shared.BuchFormat
import org.readium.r2.navigator.OverflowableNavigator
import org.readium.r2.navigator.VisualNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.navigator.util.DirectionalNavigationAdapter
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import kotlin.math.roundToInt

/**
 * Fragment-Fabrik der Activity. Readium-Navigatoren brauchen ihre Publikation im Konstruktor; die
 * liefert der offene Leser über [lieferant]. Stellt Android nach dem Drehen oder einem Prozess-Neustart
 * alte Navigatoren wieder her, gibt es dafür nur [Platzhalter], die [platzhalterEntfernen] gleich wieder
 * wegräumt; der Leser erzeugt danach einen frischen Navigator an der gemerkten Stelle.
 */
object NavigatorFragmente : FragmentFactory() {
    var lieferant: FragmentFactory? = null

    override fun instantiate(classLoader: ClassLoader, className: String): Fragment {
        if (className.startsWith("org.readium.")) {
            return lieferant?.instantiate(classLoader, className) ?: Platzhalter()
        }
        return super.instantiate(classLoader, className)
    }

    fun platzhalterEntfernen(fm: androidx.fragment.app.FragmentManager) {
        val alte = fm.fragments.filterIsInstance<Platzhalter>()
        if (alte.isEmpty()) return
        fm.beginTransaction().apply { alte.forEach { remove(it) } }.commitNow()
    }

    class Platzhalter : Fragment()
}

/** Tipp ins mittlere Band (30 bis 70 % der Breite) blendet die Leisten ein oder aus. */
private fun istMitte(x: Float, breite: Int): Boolean = breite > 0 && x in breite * 0.3f..breite * 0.7f

@Composable
fun ReadiumReaderScreen(vm: ReadiumReaderViewModel, titel: String, onZurueck: () -> Unit) {
    val z by vm.zustand.collectAsStateWithLifecycle()
    // Position sichern, sobald die App in den Hintergrund geht oder der Leser schliesst.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.speichernJetzt() }
    val schliessen = { vm.speichernJetzt(); onZurueck() }
    BackHandler(onBack = schliessen)
    Box(Modifier.fillMaxSize()) {
        when (val s = z) {
            Laden.Laeuft -> LadeAnzeige(Modifier.fillMaxSize())
            is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmals, Modifier.fillMaxSize())
            is Laden.Fertig -> Leser(vm, s.wert, titel, schliessen)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalReadiumApi::class)
@Composable
private fun Leser(vm: ReadiumReaderViewModel, publikation: Publication, titel: String, schliessen: () -> Unit) {
    val istPdf = vm.format == BuchFormat.PDF
    var leiste by rememberSaveable { mutableStateOf(false) }
    var inhalt by rememberSaveable { mutableStateOf(false) }
    var einstellungenOffen by rememberSaveable { mutableStateOf(false) }
    var navigator by remember { mutableStateOf<VisualNavigator?>(null) }
    val einstellungen by vm.einstellungen.collectAsStateWithLifecycle()
    val locator by vm.locator.collectAsStateWithLifecycle()

    // Vor dem ersten AndroidFragment setzen: die Activity-Fabrik baut damit den Navigator.
    remember(publikation) { NavigatorFragmente.lieferant = vm.navigatorFabrik(publikation) }
    DisposableEffect(publikation) {
        onDispose { NavigatorFragmente.lieferant = null }
    }

    val n = navigator
    LaunchedEffect(n) {
        n?.currentLocator?.collect {
            // Bei EPUB die Textstelle des ersten sichtbaren Elements mitgeben (genaue Position im Web).
            val sichtbar = if (istPdf) null else ersteSichtbareStelle { n.firstVisibleElementLocator() }
            vm.locatorGewechselt(it, sichtbar)
        }
    }
    LaunchedEffect(n, einstellungen) {
        (n as? EpubNavigatorFragment)?.submitPreferences(einstellungen.alsEpubPreferences())
    }

    val beiNavigator: (Fragment) -> Unit = { f ->
        if (f is VisualNavigator && navigator !== f) {
            // Ränder blättern, die Mitte blendet die Leisten ein.
            (f as? OverflowableNavigator)?.let { f.addInputListener(DirectionalNavigationAdapter(it)) }
            f.addInputListener(object : InputListener {
                override fun onTap(event: TapEvent): Boolean {
                    if (!istMitte(event.point.x, f.view?.width ?: 0)) return false
                    leiste = !leiste
                    return true
                }
            })
            navigator = f
        }
    }

    // Ränder und Prozentanzeige in den Farben des EPUB-Themas; PDF bleibt beim App-Thema.
    val hintergrund = if (istPdf) MaterialTheme.colorScheme.background else Color(einstellungen.thema.readium.backgroundColor)
    val schrift = if (istPdf) MaterialTheme.colorScheme.onBackground else Color(einstellungen.thema.readium.contentColor)
    // Dunkle Statusleisten-Symbole auf hellem Grund (sonst weiss auf weiss im hellen Thema);
    // die eingeblendete Leiste hat die App-Farben.
    val hellerGrund = if (leiste) MaterialTheme.colorScheme.surface.luminance() > 0.5f else hintergrund.luminance() > 0.5f
    val ansicht = LocalView.current
    DisposableEffect(hellerGrund) {
        val fenster = (ansicht.context as? Activity)?.window
        val steuerung = fenster?.let { WindowCompat.getInsetsController(it, ansicht) }
        val vorher = steuerung?.isAppearanceLightStatusBars
        steuerung?.isAppearanceLightStatusBars = hellerGrund
        onDispose { if (vorher != null) steuerung.isAppearanceLightStatusBars = vorher }
    }
    Box(Modifier.fillMaxSize().background(hintergrund)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(bottom = 24.dp)) {
            if (istPdf) {
                AndroidFragment(PdfNavigatorFragment::class.java, Modifier.fillMaxSize(), onUpdate = beiNavigator)
            } else {
                AndroidFragment(EpubNavigatorFragment::class.java, Modifier.fillMaxSize(), onUpdate = beiNavigator)
            }
        }
        // Fortschritt immer sichtbar am unteren Rand.
        val prozent = ((locator?.locations?.totalProgression ?: 0.0) * 100).roundToInt()
        Text(
            "$prozent %",
            style = MaterialTheme.typography.labelMedium,
            color = schrift,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 4.dp),
        )
        if (leiste) {
            Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                Row(Modifier.statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = schliessen) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                    Text(titel, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (publikation.tableOfContents.isNotEmpty()) {
                        IconButton(onClick = { inhalt = true }) { Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Inhaltsverzeichnis") }
                    }
                    if (!istPdf) {
                        IconButton(onClick = { einstellungenOffen = true }) { Icon(Icons.Default.Settings, contentDescription = "Leseeinstellungen") }
                    }
                }
            }
        }
    }

    if (inhalt) {
        ModalBottomSheet(onDismissRequest = { inhalt = false }) {
            Inhaltsverzeichnis(publikation.tableOfContents) { link ->
                inhalt = false
                leiste = false
                // Ein Sprung zurück im Inhaltsverzeichnis ist ausdrücklich gewollt.
                // Nur mit Navigator: sonst käme nie eine Stelle zurück, die den Sprung verbraucht.
                navigator?.let {
                    vm.inhaltGewaehlt()
                    it.go(link)
                }
            }
        }
    }
    if (einstellungenOffen) {
        ModalBottomSheet(onDismissRequest = { einstellungenOffen = false }) {
            Einstellungen(einstellungen, vm::einstellungenAendern)
        }
    }
}

private data class Eintrag(val link: Link, val tiefe: Int)

private fun flach(links: List<Link>, tiefe: Int = 0): List<Eintrag> =
    links.flatMap { listOf(Eintrag(it, tiefe)) + flach(it.children, tiefe + 1) }

@Composable
private fun Inhaltsverzeichnis(toc: List<Link>, onWahl: (Link) -> Unit) {
    val eintraege = remember(toc) { flach(toc) }
    LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
        item { Text("Inhalt", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp)) }
        items(eintraege) { e ->
            Text(
                e.link.title ?: e.link.href.toString(),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onWahl(e.link) }
                    .padding(start = 16.dp + 16.dp * e.tiefe, end = 16.dp, top = 12.dp, bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun Einstellungen(e: LeseEinstellungen, aendern: (LeseEinstellungen) -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Schriftgrösse", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(onClick = { aendern(e.kleiner()) }, enabled = e.schriftgroesse > LeseEinstellungen.MIN) { Text("A−") }
            Text("${(e.schriftgroesse * 100).roundToInt()} %", style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = { aendern(e.groesser()) }, enabled = e.schriftgroesse < LeseEinstellungen.MAX) { Text("A+") }
        }
        Text("Thema", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LeseThema.entries.forEach { t ->
                FilterChip(selected = e.thema == t, onClick = { aendern(e.copy(thema = t)) }, label = { Text(t.titel) })
            }
        }
    }
}
