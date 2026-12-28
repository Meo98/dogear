package app.liber.app.verwaltung

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.liber.app.ui.FehlerAnzeige
import app.liber.app.ui.LadeAnzeige
import app.liber.app.ui.Laden
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Vollbild «Bearbeiten» über dem Detail, wie das `BearbeitenBlatt` im Web. [onGespeichert] schliesst es
 * (das Detail lädt danach neu); [onRechteVeraltet] nach einem 403.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BearbeitenScreen(
    vm: BearbeitenViewModel,
    onZurueck: () -> Unit,
    onGespeichert: () -> Unit,
    onRechteVeraltet: () -> Unit,
) {
    val zustand by vm.zustand.collectAsStateWithLifecycle()
    val laeuft by vm.laeuft.collectAsStateWithLifecycle()
    val gespeichert by vm.gespeichert.collectAsStateWithLifecycle()
    LaunchedEffect(gespeichert) { if (gespeichert) onGespeichert() }
    LaunchedEffect(vm) { vm.rechteVeraltet.collect { onRechteVeraltet() } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Bearbeiten") },
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Abbrechen") }
                },
                actions = {
                    TextButton(onClick = vm::speichern, enabled = zustand is Laden.Fertig && !laeuft) { Text("Speichern") }
                },
            )
        },
    ) { innen ->
        val m = Modifier.padding(innen)
        when (val z = zustand) {
            Laden.Laeuft -> LadeAnzeige(m)
            is Laden.Fehler -> FehlerAnzeige(z.text, vm::neuLaden, m)
            is Laden.Fertig -> Formular(vm, m)
        }
    }
}

@Composable
private fun Formular(vm: BearbeitenViewModel, modifier: Modifier) {
    val fehlerFeld by vm.fehlerFeld.collectAsStateWithLifecycle()
    val konflikt by vm.konflikt.collectAsStateWithLifecycle()
    val meldung by vm.meldung.collectAsStateWithLifecycle()
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val text = meldung
        if (konflikt && text != null) {
            // 409: Eingaben bleiben; «Neu laden» holt den neuen Stand (und verwirft sie).
            OutlinedCard(border = BorderStroke(1.dp, MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::neuLaden) { Text("Neu laden") }
                }
            }
        }
        Feld(vm.titel, "titel", fehlerFeld, MAX_TITEL)
        val titel by vm.titel.collectAsStateWithLifecycle()
        titelVorschlag(titel)?.let { v ->
            TextButton(onClick = vm::vorschlagUebernehmen) { Text("Vorschlag: $v übernehmen") }
        }
        Feld(vm.autor, "autoren", fehlerFeld, MAX_AUTOR_FELD, hilfe = "Mehrere mit Komma trennen, höchstens $MAX_AUTOREN Autoren")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Feld(vm.reihe, "reihe", fehlerFeld, MAX_REIHE, Modifier.weight(1f))
            Feld(vm.nummer, "reihenNummer", fehlerFeld, MAX_NUMMER, Modifier.width(96.dp))
        }
        Feld(vm.beschreibung, "beschreibung", fehlerFeld, MAX_BESCHREIBUNG, einzeilig = false)
        if (!konflikt && text != null) Text(text, color = MaterialTheme.colorScheme.error)
    }
}

/** Ein Feld mit Beschriftung aus [BEARBEITEN_FELDER]; mehr als [max] Zeichen nimmt es nicht an. */
@Composable
private fun Feld(
    wert: MutableStateFlow<String>,
    feld: String,
    fehlerFeld: String?,
    max: Int,
    modifier: Modifier = Modifier.fillMaxWidth(),
    hilfe: String? = null,
    einzeilig: Boolean = true,
) {
    // Lokaler Compose-Zustand, damit die Tastatur synchron bleibt; Änderungen von aussen (Neu laden) kommen nach.
    var text by remember(wert) { mutableStateOf(wert.value) }
    LaunchedEffect(wert) { wert.collect { if (it != text) text = it } }
    val beschriftung = BEARBEITEN_FELDER.getValue(feld)
    val ungueltig = fehlerFeld == feld
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it.take(max)
            wert.value = text
        },
        label = { Text(beschriftung) },
        isError = ungueltig,
        singleLine = einzeilig,
        minLines = if (einzeilig) 1 else 6,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        supportingText = when {
            ungueltig -> ({ Text("Ungültig: $beschriftung") })
            hilfe != null -> ({ Text(hilfe) })
            else -> null
        },
        modifier = modifier,
    )
}
