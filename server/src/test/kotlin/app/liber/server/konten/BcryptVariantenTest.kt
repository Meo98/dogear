package app.liber.server.konten

import com.password4j.BcryptFunction
import com.password4j.types.Bcrypt
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** bcrypt aus ABS kommt auch als `$2b$` und `$2y$` vor (aufgeschobene Kleinigkeit aus Etappe 2). */
class BcryptVariantenTest {

    @Test
    fun bcrypt2bUnd2y() {
        for ((typ, praefix) in listOf(Bcrypt.B to "\$2b\$", Bcrypt.Y to "\$2y\$")) {
            val hash = BcryptFunction.getInstance(typ, 8).hash("geheim-leser1").result
            assertTrue(hash.startsWith(praefix), hash)
            assertTrue(Passwoerter.pruefen("geheim-leser1", hash), praefix)
            assertFalse(Passwoerter.pruefen("geheim-leser2", hash), praefix)
            assertTrue(Passwoerter.brauchtNeuHash(hash), praefix)
        }
    }
}
