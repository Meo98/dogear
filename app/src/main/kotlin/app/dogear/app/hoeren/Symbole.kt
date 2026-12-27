package app.dogear.app.hoeren

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Die wenigen Symbole, die `material-icons-core` nicht mitbringt (24×24, einfarbig). */
private fun symbol(name: String, pfad: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(PathParser().parsePathString(pfad).toNodes(), fill = SolidColor(Color.Black))
        .build()

object Symbole {
    val Pause: ImageVector by lazy { symbol("Pause", "M6 19h4V5H6v14zm8-14v14h4V5h-4z") }
    val KapitelVor: ImageVector by lazy { symbol("KapitelVor", "M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z") }
    val KapitelZurueck: ImageVector by lazy { symbol("KapitelZurueck", "M6 6h2v12H6zm3.5 6l8.5 6V6z") }
}
