package app.dogear.app.hoeren

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Cover
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz

/** «1,5×» bzw. «0,75×» (ohne überflüssige Nullen). */
private fun tempoText(f: Float): String =
    (if (f == f.toInt().toFloat()) "${f.toInt()}" else f.toString().trimEnd('0')).replace('.', ',') + "×"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(vm: PlayerViewModel, api: ServerApi, onZurueck: () -> Unit) {
    val a by vm.zustand.collectAsStateWithLifecycle()
    val rest by vm.schlaftimer.restMs.collectAsStateWithLifecycle()
    val kapitelende by vm.schlaftimer.kapitelendeAktiv.collectAsStateWithLifecycle()
    var listeOffen by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                },
            )
        },
    ) { innen ->
        val m = Modifier.padding(innen)
        if (a.buchId == null) {
            Column(
                m.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                Text(a.fehler ?: "Nichts geladen", textAlign = TextAlign.Center)
                if (a.fehler != null) Button(onClick = vm::nochmals) { Text("Nochmals") }
            }
            return@Scaffold
        }
        Column(
            m.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Cover(BuchKurz(a.buchId!!, a.titel, a.autor, null, BuchFormat.HOERBUCH, 0L, null), api, Modifier.width(240.dp))
            Text(a.titel, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            a.autor?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            if (a.kapitelListe.isNotEmpty()) {
                TextButton(onClick = { listeOffen = true }) {
                    Text("${a.kapitelIndex + 1}/${a.kapitelListe.size} · ${a.kapitelTitel}", maxLines = 1)
                }
            }
            a.fehler?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
                Button(onClick = vm::nochmals) { Text("Nochmals") }
            }
            Regler(a, vm)
            Text(restzeitText(a.restGesamt), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = vm::vorigesKapitel) { Icon(Symbole.KapitelZurueck, contentDescription = "Voriges Kapitel") }
                OutlinedButton(onClick = vm::zurueck30) { Text("−30 s") }
                FilledIconButton(onClick = vm::abspielenPause, modifier = Modifier.size(64.dp)) {
                    Icon(
                        if (a.laeuft) Symbole.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (a.laeuft) "Pause" else "Abspielen",
                        modifier = Modifier.size(36.dp),
                    )
                }
                OutlinedButton(onClick = vm::vor30) { Text("+30 s") }
                IconButton(onClick = vm::naechstesKapitel) { Icon(Symbole.KapitelVor, contentDescription = "Nächstes Kapitel") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TEMPI.forEach { t ->
                    FilterChip(selected = a.tempo == t, onClick = { vm.tempo(t) }, label = { Text(tempoText(t)) })
                }
            }
            SchlaftimerAuswahl(vm, rest, kapitelende, a.kapitelListe.isNotEmpty())
            Spacer(Modifier.height(16.dp))
        }
    }
    if (listeOffen) KapitelBlatt(a, onWaehlen = { vm.kapitel(it); listeOffen = false }, onSchliessen = { listeOffen = false })
}

/** Regler über das aktuelle Kapitel (nicht das Buch), mit Zeiten darunter. */
@Composable
private fun Regler(a: PlayerAnsicht, vm: PlayerViewModel) {
    var ziehen by remember { mutableStateOf<Float?>(null) }
    val anteil = ziehen ?: a.reglerAnteil
    Slider(
        value = anteil,
        onValueChange = { ziehen = it },
        onValueChangeFinished = {
            ziehen?.let(vm::reglerLoslassen)
            ziehen = null
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(zeitText(a.kapitelDauer * anteil), style = MaterialTheme.typography.bodySmall)
        Text(zeitText(a.kapitelDauer), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SchlaftimerAuswahl(vm: PlayerViewModel, restMs: Long?, kapitelende: Boolean, hatKapitel: Boolean) {
    var offen by remember { mutableStateOf(false) }
    val text = when {
        restMs != null -> "Schlaftimer ${zeitText(restMs / 1000.0)}"
        kapitelende -> "Schlaftimer: Kapitelende"
        else -> "Schlaftimer"
    }
    Box {
        OutlinedButton(onClick = { offen = true }) { Text(text) }
        DropdownMenu(expanded = offen, onDismissRequest = { offen = false }) {
            SCHLAFTIMER_MINUTEN.forEach { n ->
                DropdownMenuItem(text = { Text("$n min") }, onClick = { offen = false; vm.schlaftimerMinuten(n) })
            }
            if (hatKapitel) {
                DropdownMenuItem(text = { Text("Kapitelende") }, onClick = { offen = false; vm.schlaftimerKapitelende() })
            }
            DropdownMenuItem(text = { Text("Aus") }, onClick = { offen = false; vm.schlaftimerAus() })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KapitelBlatt(a: PlayerAnsicht, onWaehlen: (Int) -> Unit, onSchliessen: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onSchliessen) {
        val liste = rememberLazyListState()
        LaunchedEffect(Unit) { liste.scrollToItem((a.kapitelIndex - 2).coerceAtLeast(0)) }
        LazyColumn(state = liste) {
            itemsIndexed(a.kapitelListe) { i, k ->
                val aktuell = i == a.kapitelIndex
                Row(
                    Modifier.fillMaxWidth().clickable { onWaehlen(i) }.padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        k.titel.ifBlank { "Kapitel ${i + 1}" },
                        Modifier.weight(1f),
                        maxLines = 1,
                        fontWeight = if (aktuell) FontWeight.Bold else null,
                        color = if (aktuell) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(zeitText(k.start), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
