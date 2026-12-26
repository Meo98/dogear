package app.dogear.app.bibliothek

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dogear.app.daten.ServerApi
import app.dogear.app.ui.BuchKachel
import app.dogear.app.ui.FehlerAnzeige
import app.dogear.app.ui.LadeAnzeige
import app.dogear.app.ui.Laden
import app.dogear.shared.BuchKurz

@Composable
fun BibliothekScreen(vm: BibliothekViewModel, api: ServerApi, onBuch: (BuchKurz) -> Unit, modifier: Modifier = Modifier) {
    // Zurück vom Leser oder aus dem Hintergrund: Fortschritt und «Weiterlesen» neu holen.
    LifecycleResumeEffect(Unit) { vm.aktualisieren(); onPauseOrDispose {} }
    val z by vm.zustand.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    Column(modifier) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BibliothekFilter.entries.forEach { f ->
                FilterChip(selected = f == filter, onClick = { vm.filter(f) }, label = { Text(f.titel) })
            }
        }
        when (val s = z) {
            Laden.Laeuft -> LadeAnzeige()
            is Laden.Fehler -> FehlerAnzeige(s.text, vm::nochmals)
            is Laden.Fertig -> LazyVerticalGrid(
                columns = GridCells.Adaptive(110.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(s.wert, key = { it.id }) { b -> BuchKachel(b, api, { onBuch(b) }) }
            }
        }
    }
}
