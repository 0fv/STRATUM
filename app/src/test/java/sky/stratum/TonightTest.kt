package sky.stratum

import java.io.File
import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TonightTest {
    private val day = LocalDate.of(2026, 12, 13)
    private val site = Limits(31.2, 121.5, 20.0, 90.0, null, emptyList())
    private val zone = ZoneId.of("Asia/Shanghai")
    private val m42 = Target("M 42", 83.82, -5.39, "Orion", 5, 4.0)

    @Test fun localNightAndClockChanges() = runBlocking {
        val ny = ZoneId.of("America/New_York")
        assertEquals(day, nightDate(day.plusDays(1).atTime(1, 0).atZone(zone),site))
        assertEquals(day, nightDate(day.atTime(10, 0).atZone(zone),site))
        for ((date, hours) in listOf("2026-03-07" to 23, "2026-10-31" to 25)) {
            val sky = NightSky.load(site, LocalDate.parse(date), ny)
            assertEquals(hours*6+1, sky.ticks.size)
            assertTrue(sky.ticks.zipWithNext().all { (a,b) -> b.ms-a.ms == 600000L })
        }
    }

    @Test fun maskHourAndTwilightMatchSiteChecks() = runBlocking {
        val limits = site.copy(hour=3.5, max=70.0, mask=listOf(30.0,15.0,25.0,60.0,25.0,50.0,20.0,25.0))
        val sky = NightSky.load(limits, day, zone)
        val eod = m42.date(sky.midnight)
        val expected = sky.ticks.indices.filter { i ->
            val t = sky.ticks[i]
            t.sunAlt <= -18 && m42.distance(t.moon) >= 20 && limits.reject(eod,t.ms) == null
        }
        assertTrue(expected.isNotEmpty())
        val actual = NightSearch(sky, SkyFilter(-18,20)).assess(m42)
        assertEquals(expected, actual.windows.flatMap { it.first..it.last })
        for (half in 1..2) {
            val pick = NightSearch(sky,SkyFilter(-6,0,half)).assess(m42)
            assertNotNull(pick.best)
            assertTrue(pick.windows.all { if(half==1) sky.ticks[it.last].ms<=sky.midnight else sky.ticks[it.first].ms>=sky.midnight })
        }
    }

    @Test fun splitWindowsMoonAndIsolatedSamples() = runBlocking {
        val real = NightSky.load(site, day, zone)
        val away = m42.copy(ra=200.0)
        val sky = real.copy(ticks=List(12) { i ->
            SkyTick(real.midnight + 600000L*i, if(i==1) -5.0 else -20.0, if(i==5) m42 else away, 0.0)
        })
        val pick = NightSearch(sky,SkyFilter()).assess(m42)
        assertEquals(listOf(20,50),pick.windows.map { it.minutes })
        assertEquals(6,pick.best!!.first)
        assertEquals(90,NightSearch(sky,SkyFilter(moon=0)).assess(m42).best!!.minutes)
        assertNull(NightSearch(sky.copy(site=site.copy(mask=List(8){90.0})),SkyFilter()).assess(m42).best)
    }

    @Test fun filterAndSavedObjects() = runBlocking {
        val search = NightSearch(NightSky.load(site,day,zone), SkyFilter(moon=0))
        val catalog = listOf(m42,m42.copy(name="Faint",magnitude=null),
            m42.copy(name="South",dec=-85.0),m42.copy(name="Star",kind=0))
        assertEquals(listOf(m42),search.find(catalog,SkyGroup.NEBULAE,emptySet(),6,"m42",false).map { it.target })
        assertEquals(2,search.find(catalog,SkyGroup.NEBULAE,emptySet(),null,"orion",true).size)
        val saved = search.find(catalog,SkyGroup.SAVED,setOf("South","Faint"),3,"",false)
        assertEquals(listOf("Faint","South"),saved.map { it.target.name })
        assertNull(saved.last().best)
        assertTrue(search.find(catalog,SkyGroup.GALAXIES,emptySet(),null,"",false).isEmpty())
    }

    @Test fun draftTimeRoundTrip() {
        val now = Instant.parse("2026-12-13T18:00:00Z").toEpochMilli()
        val fields = SkyFilter(-18,45).draftWindow(now,now+3600000)
        val r = Recipe(fields.filterValues { it.isNotEmpty() })
        assertEquals(now,scheduleTime(r["startAt"]))
        assertEquals(now+3600000,scheduleTime(r["stopAt"]))
        assertEquals("45",r["moonMin"])
        assertEquals("-18",r["sunMax"])
        assertTrue(runCatching { SkyFilter().draftWindow(now,now) }.isFailure)
    }

    @Test fun bundledCatalog() {
        val rows = File("app/src/main/assets/sky.tsv").readLines().map { it.split('\t') }
        assertEquals(14194,rows.size)
        assertEquals(rows.size,rows.map { it.first() }.toSet().size)
        assertTrue(rows.all { it.size==6 && it[4].toInt() in 0..255 && (it[5].isEmpty() || it[5].toDouble().isFinite()) })
        assertEquals("8",rows.single { it[0]=="M 31" }[4])
        assertEquals("-1.44",rows.single { it[0]=="Sirius" }[5])
    }
}
