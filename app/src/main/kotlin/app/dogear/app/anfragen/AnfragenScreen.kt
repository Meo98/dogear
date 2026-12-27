package app.dogear.app.anfragen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import app.dogear.shared.Anfrage
import app.dogear.shared.AnfrageStand
import app.dogear.shared.Art

/** Abschnitt «Meine Anfragen»; aktualisiert sich alle 10 s, solange er sichtbar (RESUMED) ist. */
@Composable
fun AnfragenScreen(vm: AnfragenViewModel, onBuch: (String) -> Unit, modifier: Modifier = Modifier) {
    LifecycleResumeEffect(vm) {
        vm.sichtbar(true)
        onPauseOrDispose { vm.sichtbar(false) }
    }
    val z by vm.zustand.collectAsStateWithLifecycle()
    val meldung by vm.meldung.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(meldung) {
        val m = meldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.meldungGezeigt()
    }
    Column(modifier.fillMaxSize()) {
        // Rechts Platz für das Konto-Menü der Navigation.
        Text("Meine Anfragen", Modifier.padding(start = 16.dp, top = 16.dp, end = 64.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
        when (val s = z) {
            Laden.Laeuft -> LadeAnzeige()
            is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmalsLaden)
            is Laden.Fertig -> if (s.wert.isEmpty()) {
                Text("Noch keine Anfragen. Such ein Buch und tippe auf «Buch anfordern».", Modifier.padding(16.dp))
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(s.wert, key = { it.id }) { a -> AnfrageZeile(a, vm, onBuch) }
                }
            }
        }
        SnackbarHost(snackbar)
    }
}

@Composable
private fun AnfrageZeile(a: Anfrage, vm: AnfragenViewModel, onBuch: (String) -> Unit) {
    val buchId = a.buchId
    val oeffnen = a.stand == AnfrageStand.IN_BIBLIOTHEK && buchId != null
    Row(
        Modifier.fillMaxWidth().then(if (oeffnen) Modifier.clickable { onBuch(buchId!!) } else Modifier).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(a.titel, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val art = if (a.art == Art.HOERBUCH) "Hörbuch" else "Buch"
            Text(
                listOfNotNull(a.autoren.takeIf { it.isNotEmpty() }?.joinToString(", "), art).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            a.meldung?.let { meldung ->
                when (a.stand) {
                    AnfrageStand.FEHLGESCHLAGEN ->
                        Text(meldung, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    // «Fertig» mit Hinweis: Buch ist da, nur nicht automatisch zugeordnet.
                    AnfrageStand.FERTIG -> Text(meldung, style = MaterialTheme.typography.bodySmall)
                    else -> {}
                }
            }
        }
        if (a.nochmalsMoeglich) TextButton(onClick = { vm.nochmals(a) }) { Text("Nochmals") }
        AssistChip(onClick = { if (oeffnen) onBuch(buchId!!) }, label = { Text(standText(a)) })
    }
}
