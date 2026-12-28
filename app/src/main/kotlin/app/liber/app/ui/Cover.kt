package app.liber.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.liber.app.daten.ApiFehler
import app.liber.app.daten.ServerApi
import app.liber.app.offline.DownloadAblage
import app.liber.shared.BuchKurz
import coil3.SingletonImageLoader
import coil3.compose.SubcomposeAsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import kotlin.coroutines.cancellation.CancellationException

/** Heruntergeladene Bücher; ihr `cover.jpg` geht dem Server vor (auch ohne Netz). Gesetzt in [Navigation]. */
val LocalDownloads = staticCompositionLocalOf<DownloadAblage?> { null }

/** Bild eines Covers: lokale Datei (ohne Header) oder Adresse mit Anmelde-Header; `null`, solange nicht bekannt. */
private data class CoverQuelle(val daten: Any, val header: Pair<String, String>?)

private fun anfrage(kontext: android.content.Context, q: CoverQuelle): ImageRequest =
    ImageRequest.Builder(kontext).data(q.daten).apply {
        q.header?.let { httpHeaders(NetworkHeaders.Builder().add(it.first, it.second).build()) }
    }.build()

/**
 * Vergisst ein Server-Cover im Speicher- und Platten-Cache von Coil (nach «Cover ändern»). Danach lädt jedes
 * neu zusammengesetzte [Cover] das Bild frisch vom Server; ein schon angezeigtes behält das alte bis dahin.
 */
@OptIn(coil3.annotation.ExperimentalCoilApi::class)
fun coverCacheLeeren(kontext: android.content.Context, url: String) {
    val lader = SingletonImageLoader.get(kontext)
    lader.memoryCache?.let { cache -> cache.keys.filter { it.key == url }.forEach { cache.remove(it) } }
    lader.diskCache?.remove(url)
}

/** Titelinitialen: erste Buchstaben der ersten zwei Wörter. */
fun initialen(titel: String): String =
    titel.split(Regex("\\s+")).filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }
        .ifEmpty { "?" }

/** Cover 2:3 mit Fortschrittsbalken (wenn gelesen). Ohne Bild: Fläche mit Initialen. */
@Composable
fun Cover(buch: BuchKurz, api: ServerApi, modifier: Modifier = Modifier) {
    val downloads = LocalDownloads.current
    val quelle by produceState<CoverQuelle?>(null, buch.id, downloads) {
        value = try {
            downloads?.cover(buch.id)?.let { CoverQuelle(it, null) } ?: CoverQuelle(api.coverUrl(buch.id), api.authHeader())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFehler) {
            null
        }
    }
    val form = RoundedCornerShape(8.dp)
    Box(modifier.aspectRatio(2f / 3f).clip(form)) {
        val ersatz: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                Text(
                    initialen(buch.titel),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        val q = quelle
        if (q == null) {
            ersatz()
        } else {
            val anfrage = anfrage(LocalContext.current, q)
            SubcomposeAsyncImage(
                model = anfrage,
                contentDescription = buch.titel,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { ersatz() },
                error = { ersatz() },
            )
        }
        val anteil = buch.fortschritt
        if (anteil != null && anteil > 0.0) {
            LinearProgressIndicator(
                progress = { anteil.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp),
            )
        }
    }
}

/** Cover eines Suchfunds (2:3): lädt `coverUrl` vom Server mit Anmelde-Header; ohne Bild Initialen. */
@Composable
fun FundCover(coverUrl: String?, titel: String, api: ServerApi, modifier: Modifier = Modifier) {
    val quelle by produceState<CoverQuelle?>(null, coverUrl) {
        value = if (coverUrl == null) null else try {
            CoverQuelle(api.quelleCoverUrl(coverUrl), api.authHeader())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFehler) {
            null
        }
    }
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp))) {
        val ersatz: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                Text(initialen(titel), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        val q = quelle
        if (q == null) {
            ersatz()
        } else {
            val anfrage = anfrage(LocalContext.current, q)
            SubcomposeAsyncImage(
                model = anfrage,
                contentDescription = titel,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { ersatz() },
                error = { ersatz() },
            )
        }
    }
}
