package app.dogear.app.verlauf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.Cover
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import app.dogear.shared.VerlaufEintrag

/** Reiter «Gelesen & gehört»: zuletzt Gelesenes/Gehörtes mit Stand, darunter Abgeschlossenes. */
@Composable
fun VerlaufScreen(vm: VerlaufViewModel, api: ServerApi, onBuch: (String) -> Unit, modifier: Modifier = Modifier) {
    LifecycleResumeEffect(vm) { vm.aktualisieren(); onPauseOrDispose {} }
    val z by vm.zustand.collectAsStateWithLifecycle()
    when (val s = z) {
        Laden.Laeuft -> LadeAnzeige(modifier)
        is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmals, modifier)
        is Laden.Fertig ->
            if (s.wert.leer) {
                Text("Noch nichts gelesen oder gehört", modifier.padding(16.dp))
            } else {
                LazyColumn(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (s.wert.zuletzt.isNotEmpty()) {
                        item(key = "kopf-zuletzt") { Abschnitt("Zuletzt") }
                        itemsIndexed(s.wert.zuletzt, key = { i, _ -> "z$i" }) { _, e -> Zeile(e, api, onBuch) }
                    }
                    if (s.wert.abgeschlossen.isNotEmpty()) {
                        item(key = "kopf-fertig") { Abschnitt("Abgeschlossen") }
                        itemsIndexed(s.wert.abgeschlossen, key = { i, _ -> "a$i" }) { _, e -> Zeile(e, api, onBuch) }
                    }
                }
            }
    }
}

@Composable
private fun Abschnitt(titel: String) {
    Text(titel, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Zeile(e: VerlaufEintrag, api: ServerApi, onBuch: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onBuch(e.buch.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Cover(e.buch, api, Modifier.width(56.dp))
        Column(Modifier.weight(1f)) {
            Text(e.buch.titel, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            e.buch.autor?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(standZeile(e), style = MaterialTheme.typography.bodySmall)
        }
    }
}
