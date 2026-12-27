package app.dogear.app.suche

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.FundCover
import app.dogear.shared.Art
import app.dogear.shared.Fund

/** Detail eines Suchfunds aus dem übergebenen [Fund] (kein Server-Aufruf beim Öffnen); Anfordern über [a]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FundDetailScreen(fund: Fund, api: ServerApi, a: Anforderer, onZurueck: () -> Unit, onBuch: (String) -> Unit) {
    val meldung by a.meldung.collectAsStateWithLifecycle()
    val anfordernd by a.anfordernd.collectAsStateWithLifecycle()
    val angefordert by a.angefordert.collectAsStateWithLifecycle()
    val blatt by a.blatt.collectAsStateWithLifecycle()
    val vorhanden by a.schonVorhanden.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(meldung) {
        val m = meldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        a.meldungGezeigt()
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                },
            )
        },
    ) { innen ->
        Column(
            Modifier.padding(innen).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                FundCover(fund.coverUrl, fund.titel, api, Modifier.width(200.dp))
            }
            Text(fund.titel, style = MaterialTheme.typography.headlineSmall)
            if (fund.autoren.isNotEmpty()) Text(fund.autoren.joinToString(", "), style = MaterialTheme.typography.titleMedium)
            val reihe = fund.reihe?.let { r -> fund.reihenNummer?.let { "$r · Band ${nummerText(it)}" } ?: r }
            val zeile = listOfNotNull(reihe, fund.jahr?.toString()).joinToString(" · ")
            if (zeile.isNotEmpty()) Text(zeile, style = MaterialTheme.typography.bodyMedium)
            fund.beschreibung?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Art.entries.forEach { art ->
                val schluessel = anforderSchluessel(fund, art)
                AnfordernKnopf(
                    if (art == Art.BUCH) "Buch anfordern" else "Hörbuch anfordern",
                    laeuft = schluessel in anfordernd,
                    erledigt = schluessel in angefordert,
                    gefuellt = art == Art.BUCH,
                ) { a.anfordern(fund, art) }
            }
            TextButton(onClick = { a.blattOeffnen(fund) }) { Text("Andere Version") }
        }
    }
    blatt?.let { AngeboteBlatt(it, a) }
    vorhanden?.let { VorhandenDialog(it, onBuch, a) }
}

/** «2.0» wird «2», «1.5» bleibt «1.5». */
private fun nummerText(n: Double): String = if (n == Math.floor(n)) n.toLong().toString() else n.toString()

@Composable
private fun AnfordernKnopf(text: String, laeuft: Boolean, erledigt: Boolean, gefuellt: Boolean, onClick: () -> Unit) {
    val aktiv = !laeuft && !erledigt
    val inhalt: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        when {
            laeuft -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            !erledigt -> Icon(Icons.Default.Add, contentDescription = null, Modifier.size(16.dp))
        }
        Text(if (erledigt) "Angefordert" else text, Modifier.padding(start = 4.dp), maxLines = 1)
    }
    val m = Modifier.fillMaxWidth()
    if (gefuellt) Button(onClick, m, enabled = aktiv, content = inhalt) else OutlinedButton(onClick, m, enabled = aktiv, content = inhalt)
}
