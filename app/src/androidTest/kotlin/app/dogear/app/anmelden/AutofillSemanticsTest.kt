package app.dogear.app.anmelden

import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.neuerHttpClient
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

/** Passwortmanager (Bitwarden) brauchen contentType Username/Password an den Feldern. */
class AutofillSemanticsTest {
    @get:Rule val regel = createComposeRule()

    @Test
    fun felderTragenAutofillTyp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val sitzung = Sitzung(ctx)
        val vm = AnmeldenViewModel(ServerApi(neuerHttpClient(), sitzung), sitzung)
        regel.setContent { AnmeldenScreen(vm) }

        regel.onNodeWithTag(FELD_BENUTZER).assertIsDisplayed().assert(
            SemanticsMatcher("contentType Username") {
                it.config.getOrNull(SemanticsProperties.ContentType) == ContentType.Username
            },
        )
        regel.onNodeWithTag(FELD_PASSWORT).assertIsDisplayed().assert(
            SemanticsMatcher("contentType Password") {
                it.config.getOrNull(SemanticsProperties.ContentType) == ContentType.Password
            },
        )
    }
}
