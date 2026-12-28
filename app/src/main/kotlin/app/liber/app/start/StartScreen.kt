package app.liber.app.start

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.liber.app.daten.ServerApi
import app.liber.app.ui.BuchKachel
import app.liber.app.ui.FundCover
import app.liber.app.ui.FehlerAnzeige
import app.liber.app.ui.LadeAnzeige
import app.liber.app.ui.Laden
import app.liber.shared.BuchKurz
import app.liber.shared.Fund
import app.liber.shared.VorschlagReihe
import app.liber.shared.Vorschlaege

@Composable
fun StartScreen(
    vm: StartViewModel,
    api: ServerApi,
    onSuchen: () -> Unit,
    onBuch: (BuchKurz) -> Unit,
    onFund: (Fund) -> Unit,
    onGenres: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Zurück vom Leser oder aus dem Hintergrund: Fortschritt und «Weiterlesen» neu holen.
    LifecycleResumeEffect(Unit) { vm.aktualisieren(); onPauseOrDispose {} }
    val z by vm.zustand.collectAsStateWithLifecycle()
    val offline by vm.offline.collectAsStateWithLifecycle()
    val heruntergeladen by vm.heruntergeladen.collectAsStateWithLifecycle()
    val vorschlaege by vm.vorschlaege.collectAsStateWithLifecycle()
    // Kalter Server-Cache: solange der Start sichtbar ist, alle 5 s nachfragen, höchstens fünfmal.
    val berechnet = vorschlaege?.wirdBerechnet() == true
    val aufgegeben by vm.berechnungAufgegeben.collectAsStateWithLifecycle()
    val lebenszyklus = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(berechnet, aufgegeben) {
        if (!berechnet || aufgegeben) return@LaunchedEffect
        lebenszyklus.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.nachfragenBisFertig(MAX_NACHFRAGEN, NACHFRAGE_ABSTAND_MS)
        }
    }
    when (val s = z) {
        Laden.Laeuft -> LadeAnzeige(modifier)
        is Laden.Fehler ->
            if (offline && heruntergeladen.isNotEmpty()) {
                OfflineStart(s.text, heruntergeladen, api, vm::nochmals, onBuch, modifier)
            } else {
                FehlerAnzeige(s.text, vm::nochmals, modifier)
            }
        is Laden.Fertig -> StartInhalt(s.wert, vorschlaege, aufgegeben, vm::vorschlaegeNochmals, api, onSuchen, onBuch, onFund, onGenres, modifier)
    }
}

private const val MAX_NACHFRAGEN = 5
private const val NACHFRAGE_ABSTAND_MS = 5_000L

@Composable
private fun StartInhalt(
    d: StartDaten,
    vorschlaege: Vorschlaege?,
    aufgegeben: Boolean,
    vorschlaegeNochmals: () -> Unit,
    api: ServerApi,
    onSuchen: () -> Unit,
    onBuch: (BuchKurz) -> Unit,
    onFund: (Fund) -> Unit,
    onGenres: () -> Unit,
    modifier: Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            OutlinedCard(Modifier.fillMaxWidth().clickable(onClick = onSuchen)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, contentDescription = null)
                    Text("Suchen", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        item {
            if (d.weiter.isNotEmpty()) {
                Reihe("Weiterlesen & Weiterhören", d.weiter, api, onBuch)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Weiterlesen & Weiterhören", style = MaterialTheme.typography.titleMedium)
                    Text("Noch nichts angefangen.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        // null = lädt noch, gescheitert oder offline: keine Reihen, keine Meldung.
        if (vorschlaege != null) {
            if (vorschlaege.wirdBerechnet()) {
                item { if (aufgegeben) BerechnungAufgegeben(vorschlaegeNochmals) else Platzhalter() }
            } else {
                // Index als Schlüssel: Reihentitel und IDs können sich doppeln (LazyColumn stürzt bei doppelten Schlüsseln ab).
                itemsIndexed(vorschlaege.reihen, key = { i, _ -> i }) { _, r -> FundReihe(r, api, onFund) }
                vorschlaege.hinweis?.let { h -> item { HinweisKarte(h, onGenres) } }
            }
            if (genresAnpassenUnten(vorschlaege.hinweis)) {
                item {
                    TextButton(onClick = onGenres, Modifier.fillMaxWidth()) { Text("Genres anpassen") }
                }
            }
        }
    }
}

@Composable
private fun Platzhalter() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text("Vorschläge werden berechnet …", style = MaterialTheme.typography.bodyMedium)
    }
}

/** Der Server hat nach mehreren Nachfragen noch nichts geliefert: kein Spinner mehr, dafür «Nochmals». */
@Composable
private fun BerechnungAufgegeben(nochmals: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Vorschläge sind noch nicht da.", style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = nochmals) { Text("Nochmals") }
    }
}

/** Hinweis des Servers, wenn die gewählten Genres gerade nichts Neues liefern (Server: KEINE_NEUEN). */
internal const val HINWEIS_KEINE_NEUEN = "Zu deinen Genres gibt es gerade keine neuen Vorschläge"

/** Beschriftung des Knopfs in der Hinweiskarte: Genres sind schon gewählt → «anpassen», sonst «wählen». */
internal fun hinweisKnopf(hinweis: String): String =
    if (hinweis == HINWEIS_KEINE_NEUEN) "Genres anpassen" else "Genres wählen"

/** Unten «Genres anpassen», ausser die Hinweiskarte zeigt denselben Knopf schon. */
internal fun genresAnpassenUnten(hinweis: String?): Boolean = hinweis != HINWEIS_KEINE_NEUEN

@Composable
private fun HinweisKarte(text: String, onGenres: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onGenres) { Text(hinweisKnopf(text)) }
        }
    }
}

/** Eine Vorschlagsreihe: Fund-Kacheln mit Cover, Titel (2 Zeilen) und erstem Autor. */
@Composable
private fun FundReihe(r: VorschlagReihe, api: ServerApi, onFund: (Fund) -> Unit) {
    if (r.funde.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(r.titel, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(r.funde, key = { i, _ -> i }) { _, f -> FundKachel(f, api, { onFund(f) }, Modifier.width(110.dp)) }
        }
    }
}

@Composable
private fun FundKachel(f: Fund, api: ServerApi, onClick: () -> Unit, modifier: Modifier) {
    Column(modifier.clickable(onClick = onClick)) {
        FundCover(f.coverUrl, f.titel, api)
        Text(
            f.titel,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        f.autoren.firstOrNull()?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Ohne Verbindung: die Meldung mit «Nochmals» und darunter, was auf dem Gerät liegt. */
@Composable
private fun OfflineStart(
    text: String,
    heruntergeladen: List<BuchKurz>,
    api: ServerApi,
    nochmals: () -> Unit,
    onBuch: (BuchKurz) -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text, color = MaterialTheme.colorScheme.error)
            Button(onClick = nochmals) { Text("Nochmals") }
        }
        Reihe("Heruntergeladen", heruntergeladen, api, onBuch)
    }
}

@Composable
private fun Reihe(titel: String, buecher: List<BuchKurz>, api: ServerApi, onBuch: (BuchKurz) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(titel, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(buecher, key = { i, _ -> i }) { _, b -> BuchKachel(b, api, { onBuch(b) }, Modifier.width(110.dp)) }
        }
    }
}
