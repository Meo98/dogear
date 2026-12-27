package app.dogear.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.UUID

/**
 * Hält je geöffnetem Bildschirm (Leser, Detail) einen eigenen [ViewModelStore]. Liegt selbst im
 * Activity-Speicher und überlebt damit das Drehen; [freigeben] räumt eine Öffnung ab.
 */
class BildschirmAblagen : ViewModel() {
    private val ablagen = mutableMapOf<String, ViewModelStore>()

    fun ablage(schluessel: String): ViewModelStore = ablagen.getOrPut(schluessel) { ViewModelStore() }

    /** Schliesst die Öffnung: ihre ViewModels bekommen `onCleared`. */
    fun freigeben(schluessel: String) {
        ablagen.remove(schluessel)?.clear()
    }

    override fun onCleared() {
        ablagen.values.forEach { it.clear() }
        ablagen.clear()
    }
}

/**
 * Gibt [inhalt] eigene ViewModels, die beim Verlassen des Bildschirms abgeräumt werden (nicht erst
 * am Activity-Ende). Beim nächsten Öffnen entstehen frische ViewModels, die neu vom Server laden.
 * Beim Drehen bleiben sie erhalten.
 */
@Composable
fun EigeneViewModels(inhalt: @Composable () -> Unit) {
    // Neu je Öffnung; rememberSaveable überlebt das Drehen, nicht aber das Verlassen.
    val schluessel = rememberSaveable { UUID.randomUUID().toString() }
    val ablagen: BildschirmAblagen = viewModel()
    val activity = LocalContext.current.activity()
    val besitzer = remember(schluessel, ablagen) {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = ablagen.ablage(schluessel)
        }
    }
    DisposableEffect(schluessel, ablagen) {
        onDispose {
            // Beim Drehen wird die Komposition ebenfalls verworfen; dann nichts abräumen.
            if (activity?.isChangingConfigurations != true) ablagen.freigeben(schluessel)
        }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides besitzer) { inhalt() }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
