package app.dogear.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dogear.app.daten.ServerApi
import app.dogear.app.hoeren.restzeitText
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz

/** Cover mit Titel darunter; Grundbaustein von Reihe und Raster. */
@Composable
fun BuchKachel(buch: BuchKurz, api: ServerApi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable(onClick = onClick)) {
        Cover(buch, api)
        Text(
            buch.titel,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        val dauer = buch.dauerSekunden
        val anteil = buch.fortschritt
        if (buch.format == BuchFormat.HOERBUCH && dauer != null && anteil != null && anteil > 0.0 && anteil < 1.0) {
            Text(restzeitText(dauer * (1 - anteil)), style = MaterialTheme.typography.bodySmall)
        }
    }
}
