package sky.stratum

import java.io.File
import org.junit.Test
import org.junit.Assert.*

class ExchangeTest {
    private val t=Target("N",350.0,-7.1)
    @Test fun esq() {
        val rows=listOf(Step(name=t.name,ra=t.ra,dec=t.dec,seconds=15.5,total=9,filter=2,settings="frameType=LIGHT;gain=105.0;temp=-5.0;bin=2;roi=0,0,640,480;gap=1.0"))
        val names=mapOf(2 to "R & <red>")
        val xml=sequenceXml(rows,names)
        assertEquals(rows,readSequence(xml.byteInputStream(),t,names))
        assertTrue(runCatching { readSequence(xml.byteInputStream(),t,emptyMap()) }.isFailure)
        assertTrue(runCatching { readSequence(("<!DOCTYPE test>"+xml).byteInputStream(),t,names) }.isFailure)
    }
    @Test fun esl() {
        val xml="""<SchedulerList><Job><Name>T</Name><Coordinates><J2000RA>2</J2000RA><J2000DE>10</J2000DE></Coordinates><Sequence>/private/x.esq</Sequence><Constraints><Constraint>EnforceTwilight</Constraint></Constraints></Job></SchedulerList>"""
        val e=readSchedule(xml.byteInputStream()).single()
        assertEquals("x.esq",e.sequence)
        assertEquals(30.0,e.target.ra,0.0)
        assertEquals("-18",e.constraints["sunMax"])
        assertTrue(runCatching { readSchedule(xml.replace("EnforceTwilight","Other").byteInputStream()) }.isFailure)
    }
    @Test fun kstars() {
        val path=System.getenv("STRATUM_EKOS")
        org.junit.Assume.assumeNotNull(path)
        val schedule=File(path,"simple_test.esl").inputStream().use { readSchedule(it) }
        assertEquals(12,schedule.size)
        schedule.forEach { e ->
            val s=File(path,e.sequence).inputStream().use { readSequence(it,e.target,mapOf(1 to "Luminance"),e.constraints,e.rank) }.single()
            assertEquals(1,s.filter)
            assertEquals(10,s.priority)
            assertEquals("-18",s.recipe()["sunMax"])
            assertEquals("15",s.recipe()["altFloor"])
        }
    }
}
