package app.dogear.app.detail

import app.dogear.shared.BuchFormat
import kotlin.test.Test
import kotlin.test.assertEquals

class LesbarTest {
    @Test
    fun nurEpubPdfUndComicsSindLesbar() {
        val lesbar = BuchFormat.entries.filter { lesbar(it) }.toSet()
        assertEquals(setOf(BuchFormat.EPUB, BuchFormat.PDF, BuchFormat.CBR, BuchFormat.CBZ), lesbar)
    }
}
