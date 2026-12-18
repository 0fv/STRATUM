package sky.stratum

import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ObservationsTest {
    private val site = Limits(31.2,121.5,20.0,90.0,null,emptyList())
    private val date = LocalDate.of(2026,12,13)
    private val m42 = Target("M 42",83.82,-5.39)
    private val catalog = listOf(m42, Target("M 31",10.68,41.27))
    private fun parse(text: String) = readObservations(text.byteInputStream(), catalog)

    @Test fun pendingTargetWrapsAndSkipsObservedOrMissingObjects() {
        val all = catalog.associate { it.name to Observation() }
        val done = all + ("M 31" to Observation(seen = true))
        assertEquals(m42,nextUnseen(catalog,all,"M 31"))
        assertEquals(catalog[1],nextUnseen(catalog,all,"M 42"))
        assertEquals(m42,nextUnseen(catalog,done,"Vega"))
        assertNull(nextUnseen(catalog,done,"M 42"))
        assertNull(nextUnseen(catalog,emptyMap(),"M 42"))
        assertNull(nextUnseen(emptyList(),all,"M 42"))
    }

    @Test fun geometricCrossings() = runBlocking {
        val sky = NightSky.load(site,date,ZoneId.of("Asia/Shanghai"))
        val t = m42.date(sky.midnight)
        val events = sky.eventsFor(m42).events
        assertEquals(EventKind.entries, events.map { it.kind })
        val (rise, transit, set) = events.map { it.ms }
        fun alt(ms: Long) = t.alt(site.lat,site.lon,ms)
        assertEquals(0.0,alt(rise),.00001)
        assertEquals(0.0,alt(set),.00001)
        assertTrue(alt(rise-60000)<0 && alt(set-60000)>0)
        assertEquals(0.0,t.ha(site.lon,transit),.00001)
        assertEquals(90 - kotlin.math.abs(site.lat-t.dec),alt(transit),.00001)
        assertTrue(transit > sky.midnight)
    }

    @Test fun polarTargetsAndDst() = runBlocking {
        val ny = ZoneId.of("America/New_York")
        val fall = NightSky.load(site,LocalDate.parse("2026-10-31"),ny)
        val spring = NightSky.load(site,LocalDate.parse("2026-03-07"),ny)
        val north = fall.eventsFor(m42.copy(dec=89.0))
        val south = fall.eventsFor(m42.copy(dec=-89.0))
        assertTrue(north.alwaysUp && south.alwaysDown)
        assertTrue((north.events+south.events).all { it.kind==EventKind.TRANSIT })
        fun count(sky: NightSky, angle: Double): Int {
            val start = sky.ticks.first().ms
            val ra = (Target("",0.0,0.0).ha(site.lon,start) + angle).mod(360.0)
            val obj = Target("test",ra,0.0).date(sky.midnight,back=true)
            return sky.eventsFor(obj).events.count { it.kind==EventKind.TRANSIT }
        }
        assertEquals(2,count(fall,5.0))
        assertEquals(0,count(spring,355.0))
    }

    @Test fun nativeSessionCdataAndWishlist() {
        val preview = parse("""<oal:observations xmlns:oal="http://observation.sourceforge.net/openastronomylog">
            <geodate><name>M 31</name></geodate><targets>
            <target id="M42"><name><![CDATA[M42]]></name><notes><![CDATA[气辉 & <云>]]></notes></target>
            <target><name>star</name><position><ra>1</ra></position></target>
            <target><name>M 42</name></target></targets></oal:observations>""")
        assertEquals(mapOf("M 42" to Observation("气辉 & <云>")),preview.matched)
        assertEquals(listOf("star","M 42"),preview.skipped)
        assertEquals(catalog.map { it.name },parse("\uFEFFm42\r\n M 31\n").matched.keys.toList())
    }

    @Test fun portableNotesOptIn() {
        val entries = mapOf("M 31" to Observation("A & B\n<核> 🌌",true),"M 42" to Observation())
        val xml = observationXml(date,entries,true).decodeToString()
        assertTrue("<date>13122026</date>" in xml)
        assertEquals(entries,parse(xml).matched)
        val stripped = observationXml(date,entries,false).decodeToString()
        assertFalse("notes" in stripped)
        assertEquals(Observation("",true),parse(stripped).matched["M 31"])
    }

    @Test fun rejectMalformedUnboundedOrExternalInput() {
        for (text in listOf("", "<observations>", "<wrong/>", "x".repeat(2000001),
            """<!DOCTYPE observations [<!ENTITY a SYSTEM "file:///missing">]><observations/>""",
            "<observations><targets><target><name>M42</name><notes>"+"x".repeat(2001)+
                "</notes></target></targets></observations>")) {
            assertTrue(runCatching { parse(text) }.isFailure)
        }
    }
}
