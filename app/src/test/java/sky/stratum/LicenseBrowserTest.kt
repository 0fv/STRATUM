package sky.stratum

import org.junit.Assert.*
import org.junit.Test

class LicenseBrowserTest {
    @Test fun preservesNoticesAndUnicode() {
        val text = "© Authors\n许可条款\n" + "星🌠".repeat(9000) + "\nEND"
        val pages = licensePages(text)
        assertEquals(text, pages.joinToString(""))
        assertTrue(pages.all { it.length in 1..3000 && !it.last().isHighSurrogate() })
        assertEquals(listOf("abc\n", "123"), licensePages("abc\n123", 5))
        assertEquals(listOf("x"), licensePages("x"))
        assertTrue(licensePages("").isEmpty())
    }
}
