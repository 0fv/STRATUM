package sky.stratum

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.io.path.createTempFile
import org.junit.Assert.*
import org.junit.Test

class SettingsTest {
    @Test fun coordinatesAreSignedFreshAndFinite() {
        assertEquals("-31.123457" to "-121.456789", siteCoordinates(-31.1234568, -121.456789, 0))
        assertEquals("90.000000" to "180.000000", siteCoordinates(90.0, 180.0, 30000))
        assertNull(siteCoordinates(Double.NaN, 1.0, 100))
        assertNull(siteCoordinates(0.0, -180.1, 0))
        assertNull(siteCoordinates(91.0, 0.0, 0))
        assertNull(siteCoordinates(0.0, 0.0, 30001))
        assertNull(siteCoordinates(0.0, 0.0, -1))
    }

    @Test fun folderListingAcceptsOriginalsOnly() {
        listOf("M31.FITS", "M42.fit", "a.fits.fz", "片.RAF", "test.cr3").forEach { assertTrue(photoName(it)) }
        listOf("../outside.fits", "a/b.raf", "a.fits.part", "x.jpg", "fits", "").forEach { assertFalse(photoName(it)) }
    }

    @Test fun providerCopyVerifiesTheFullOriginal() {
        val file = createTempFile().toFile()
        try {
            val bytes = ByteArray(290165) { it.toByte() }
            file.writeBytes(bytes)
            val out = ByteArrayOutputStream()
            copyVerified(file, out) { out.toByteArray().inputStream() }
            assertArrayEquals(bytes, out.toByteArray())
            for (bad in listOf(bytes.copyOf(5), bytes + 0, bytes.clone().apply { this[2] = 0 })) {
                assertThrows(IllegalStateException::class.java) {
                    copyVerified(file, ByteArrayOutputStream()) { bad.inputStream() }
                }
            }
            assertThrows(IOException::class.java) {
                copyVerified(file, ByteArrayOutputStream()) { throw IOException("removed") }
            }
            assertArrayEquals(bytes, file.readBytes())
        } finally { file.delete() }
    }

    @Test fun indiPreservesLabelsPermissionsAndDynamicLimits() {
        val c = Indi(java.io.File("."), {}, { _, _, _ -> error("Unexpected image") })
        c.parse("""<defNumberVector device="Cam" name="CCD_FRAME" label="Region" group="Image settings" perm="rw">
            <defNumber name="X" label="Left edge" min="0" max="40" step="2">4</defNumber>
            <defNumber name="Y" label="Top edge" min="0" max="80" step="2">8</defNumber></defNumberVector>
            <setNumberVector device="Cam" name="CCD_FRAME" state="Ok"><oneNumber name="X" max="20">12</oneNumber></setNumberVector>
            <defTextVector device="Cam" name="UPLOAD_SETTINGS" perm="rw" group="Options">
            <defText name="UPLOAD_DIR" label="Folder">/foo</defText></defTextVector>
            <defLightVector device="Cam" name="STATUS" perm="rw"><defLight name="STATE">Ok</defLight></defLightVector>
            <defBLOBVector device="Cam" name="CCD1" perm="rw"><defBLOB name="DATA"/></defBLOBVector>
            <defTextVector device="Cam" name="INFO" perm="ro"><defText name="USER">abc</defText></defTextVector>
            <defTextVector device="Cam" name="SECRET" perm="wo"><defText name="KEY"/></defTextVector></indi>""".byteInputStream())
        val p = c.props.getValue("Cam/CCD_FRAME")
        assertEquals("Image settings", p.group)
        assertEquals("Region", p.label)
        assertEquals("Top edge", p.labels["Y"])
        assertEquals("8", p.fields["Y"])
        assertEquals("12", p.fields["X"])
        assertTrue(p.editable)
        for (word in listOf("region", "frame", "image", " top ", "Y")) assertTrue(p.matches(word))
        assertFalse(p.matches("wheel"))
        val spec = p.numbers.getValue("X")
        assertEquals(NumberSpec("0","20","2"), spec)
        for (v in listOf("0", "20", "1.5", "2e1")) assertTrue(spec.accepts(v))
        for (v in listOf("-1", "21", "NaN", "", "Infinity", "x")) assertFalse(spec.accepts(v))
        assertTrue(c.props.getValue("Cam/UPLOAD_SETTINGS").matches("folder"))
        assertTrue(c.props.getValue("Cam/SECRET").writeOnly)
        for (n in listOf("STATUS", "CCD1", "INFO")) assertFalse(c.props.getValue("Cam/$n").editable)
    }
}
