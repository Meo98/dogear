package app.dogear.app.anmelden

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

const val FELD_BENUTZER = "feld_benutzer"
const val FELD_PASSWORT = "feld_passwort"

@Composable
fun AnmeldenScreen(vm: AnmeldenViewModel) {
    val z by vm.zustand.collectAsState()
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Text("Dogear", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            Text("Melde dich an, um deine Bücher zu lesen.", style = MaterialTheme.typography.bodyLarge)
            OutlinedTextField(
                value = z.serverUrl, onValueChange = vm::serverUrl, label = { Text("Server") },
                placeholder = { Text("https://dein-server:8924") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                value = z.benutzer, onValueChange = vm::benutzer, label = { Text("Benutzername") },
                singleLine = true,
                // Autofill: Passwortmanager erkennen das Feld als Benutzername.
                modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username }.testTag(FELD_BENUTZER),
            )
            OutlinedTextField(
                value = z.passwort, onValueChange = vm::passwort, label = { Text("Passwort") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password }.testTag(FELD_PASSWORT),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            z.meldung?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = vm::anmelden, enabled = !z.laeuft, modifier = Modifier.fillMaxWidth()) {
                if (z.laeuft) CircularProgressIndicator(Modifier.padding(end = 8.dp)) else Text("Anmelden")
            }
        }
    }
}
