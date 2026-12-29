package app.liber.app.konto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.liber.app.ui.FehlerAnzeige
import app.liber.app.ui.LadeAnzeige
import app.liber.app.ui.Laden
import app.liber.app.verwaltung.RechteStand
import app.liber.shared.Geraet
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Rechte und Fähigkeiten wegen Netz/5xx unbekannt (wie `RECHTE_FEHLER` in `Konto.svelte`). */
const val KONTO_RECHTE_FEHLER = "Konto konnte nicht geladen werden"

private val DATUM = DateTimeFormatter.ofPattern("dd.MM.yyyy")

/** Datum wie `datum` im Web (TT.MM.JJJJ, Zeitzone des Geräts). */
fun datum(ms: Long): String = DATUM.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

private fun zeiten(g: Geraet) =
    "Angemeldet seit ${datum(g.erstellt)}" + (g.zuletztGenutzt?.let { ", zuletzt genutzt ${datum(it)}" } ?: "")

/**
 * Vollbild-Seite «Konto» wie im Web: Passwort ändern, Geräte, überall abmelden. Nur mit der Fähigkeit `konto`
 * ([verfuegbar]); sonst «Nicht verfügbar», ohne einen einzigen Konto-Aufruf.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KontoScreen(
    vm: KontoViewModel,
    /** Die Rechte werden beim Öffnen frisch geholt; vorher weder Inhalt noch «Nicht verfügbar». */
    rechteStand: RechteStand,
    verfuegbar: Boolean,
    onZurueck: () -> Unit,
    onRechteNochmals: () -> Unit,
) {
    val passwort by vm.passwort.collectAsStateWithLifecycle()
    val geraete by vm.geraete.collectAsStateWithLifecycle()
    val meldetAb by vm.meldetAb.collectAsStateWithLifecycle()
    val frage by vm.ueberallFrage.collectAsStateWithLifecycle()
    val ueberallLaeuft by vm.ueberallLaeuft.collectAsStateWithLifecycle()
    val meldung by vm.meldung.collectAsStateWithLifecycle()
    val bereit = rechteStand == RechteStand.DA && verfuegbar
    LaunchedEffect(bereit) { if (bereit) vm.starten() }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(meldung) {
        val m = meldung ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.meldungGezeigt()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Konto") },
                navigationIcon = {
                    IconButton(onClick = onZurueck) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { innen ->
        val m = Modifier.padding(innen).fillMaxSize()
        when {
            rechteStand == RechteStand.LAEDT -> LadeAnzeige(m)
            rechteStand == RechteStand.FEHLER -> FehlerAnzeige(KONTO_RECHTE_FEHLER, nochmals = onRechteNochmals, modifier = m)
            !verfuegbar -> Column(m.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nicht verfügbar", color = MaterialTheme.colorScheme.outline)
                Text(
                    "Passwort und Geräte lassen sich nur mit eigenen Liber-Konten hier verwalten.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            else -> Column(
                m.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                PasswortAendern(passwort, vm)
                Geraete(geraete, meldetAb, vm)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Ueberschrift("Überall abmelden")
                    Text(
                        "Meldet alle Geräte und Browser dieses Kontos ab, auch dieses.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Button(onClick = vm::ueberallFragen) { Text("Überall abmelden") }
                }
            }
        }
    }
    if (frage) {
        AlertDialog(
            onDismissRequest = vm::ueberallAbbrechen,
            title = { Text("Überall abmelden?") },
            text = { Text("Alle Geräte und Browser werden abgemeldet, auch dieses. Danach meldest du dich überall neu an.") },
            confirmButton = { TextButton(onClick = vm::ueberallAbmelden, enabled = !ueberallLaeuft) { Text("Überall abmelden") } },
            dismissButton = { TextButton(onClick = vm::ueberallAbbrechen) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun Ueberschrift(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
}

@Composable
private fun PasswortAendern(p: PasswortFormular, vm: KontoViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Ueberschrift("Passwort ändern")
        PasswortFeld("Altes Passwort", p.alt, vm::alt)
        PasswortFeld("Neues Passwort", p.neu, vm::neu)
        PasswortFeld("Neues Passwort wiederholen", p.wiederholung, vm::wiederholung)
        p.fehler?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        Button(
            onClick = vm::passwortAendern,
            enabled = !p.laeuft && p.alt.isNotEmpty() && p.neu.isNotEmpty() && p.wiederholung.isNotEmpty(),
        ) { Text("Passwort ändern") }
    }
}

@Composable
private fun PasswortFeld(titel: String, wert: String, onWert: (String) -> Unit) {
    OutlinedTextField(
        value = wert,
        onValueChange = onWert,
        label = { Text(titel) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Geraete(geraete: Laden<List<Geraet>>, meldetAb: Set<String>, vm: KontoViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Ueberschrift("Geräte")
        when (geraete) {
            Laden.Laeuft -> Text("Lädt …", color = MaterialTheme.colorScheme.outline)
            is Laden.Fehler -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(geraete.text, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::geraeteLaden) { Text("Nochmals") }
            }
            is Laden.Fertig -> geraete.wert.forEach { g ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(g.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        if (g.diesesGeraet) {
                            Text("Dieses Gerät", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(zeiten(g), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    TextButton(onClick = { vm.geraetAbmelden(g) }, enabled = g.id !in meldetAb) { Text("Abmelden") }
                }
            }
        }
    }
}
