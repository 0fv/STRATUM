package sky.stratum

import org.junit.Assert.*
import org.junit.Test

class SensitivityTest {
    private val cam="sim"
    private val iso=Prop(cam,"CCD_ISO","Switch","Ok",linkedMapOf("ISO0" to "Off","ISO1" to "On","ISO2" to "Off"),true,
        rule="OneOfMany",labels=mapOf("ISO0" to "Auto","ISO1" to "200","ISO2" to "ISO 1600"))
    private fun changes(parameters:String,vararg properties:Prop)=cameraChanges(Recipe.parse(parameters),properties.associateBy {it.key},cam)
    @Test fun selectsLabelNotIndex() {
        assertEquals("200",iso.sensitivityValue("iso"))
        val s=changes("iso=1600",iso).single()
        assertEquals(mapOf("ISO2" to "On"),s.entries)
        assertEquals("CCD_ISO",s.property)
        s.validate(iso)
        val cmd=vector(iso,s.entries)
        assertTrue(cmd.contains("name='ISO1'>Off") && cmd.contains("name='ISO2'>On"))
        assertFalse(s.matches(iso))
        assertTrue(s.matches(iso.copy(fields=mapOf("ISO2" to "On"))))
        assertEquals("ISO0",changes("iso=AUTO",iso).single().entries.keys.single())
        assertTrue(runCatching {changes("iso=2",iso)}.isFailure)
    }
    @Test fun missingAmbiguousUnsupportedOrReadOnly() {
        assertTrue(changes("",iso).isEmpty())
        assertTrue(changes("").isEmpty())
        assertTrue(runCatching { changes("iso=1600") }.isFailure)
        assertTrue(runCatching { changes("iso=400",iso) }.isFailure)
        assertTrue(runCatching { changes("iso=200",iso.copy(labels=iso.labels+("ISO2" to "200"))) }.isFailure)
        val ro=iso.copy(writable=false)
        assertTrue(changes("iso=200",ro).single().matches(ro))
        assertTrue(runCatching {changes("iso=1600",ro).single().validate(ro)}.isFailure)
        assertTrue(runCatching {changes("iso=200",iso.copy(device="other"))}.isFailure)
    }
    @Test fun ambiguousIndicesAndContradictoryReadback() {
        val indexed=iso.copy(fields=(0..12).associate {"ISO"+it to "Off"},labels=emptyMap())
        assertTrue(indexed.isoOptions().isEmpty())
        assertTrue(runCatching {changes("iso=10",indexed)}.isFailure)
        val invalid=iso.copy(fields=iso.fields+("ISO2" to "On"))
        assertFalse(changes("iso=1600",iso).single().matches(invalid))
        assertEquals("ISO_1600",iso.copy(labels=emptyMap(),fields=mapOf("ISO_1600" to "Off")).isoOptions()["1600"])
    }
    @Test fun numericAndGain() {
        val n=Prop(cam,"ISO","Number","Ok",mapOf("value" to "400.0"),true,
            numbers=mapOf("value" to NumberSpec("80","6400")))
        val g=Prop(cam,"CCD_CONTROLS","Number","Ok",mapOf("Gain" to "11","Offset" to "2"),true)
        assertEquals("400",n.sensitivityValue("iso"))
        assertEquals(mapOf("value" to "160"),changes("iso=160",n,g).single().entries)
        assertTrue(runCatching {changes("iso=12800",n)}.isFailure)
        assertTrue(runCatching {changes("iso=AUTO",n)}.isFailure)
        assertTrue(runCatching {changes("iso=100",g)}.isFailure)
        assertEquals(mapOf("Gain" to "50"),changes("gain=50",n,g).single().entries)
        assertEquals("Offset",changes("iso=160;offset=8",n,g).last().entries.keys.single())
        val multi=g.copy(fields=g.fields+("ISO" to "200"))
        assertEquals(mapOf("ISO" to "100"),changes("iso=100",multi).single().entries)
    }
    @Test fun storedJobsAndLegacy() {
        val legacy="frameType=LIGHT;gain=0;offset=4;gap=1"
        assertEquals(legacy,Recipe.parse(legacy).pack())
        for(raw in listOf("iso=-1","iso=0","iso=1.1","iso=NaN","iso=1600;gain=5","iso=100;isoBad=3"))
            assertTrue(raw,runCatching {Recipe.parse(raw)}.isFailure)
        val rows=listOf("1600","800","AUTO").map {
            Step(name="M31",ra=10.0,dec=41.0,seconds=30.0,total=8,filter=0,settings="frameType=DARK;iso=$it;gap=1")
        }
        assertTrue(rows[0].recipe().summary().contains("ISO 1600"))
        assertEquals(rows,readSequence(sequenceXml(rows,emptyMap()).byteInputStream(),rows.first().target(),emptyMap()))
    }
}
