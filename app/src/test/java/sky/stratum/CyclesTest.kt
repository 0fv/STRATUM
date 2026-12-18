package sky.stratum

import org.junit.Test
import org.junit.Assert.*
import java.time.*
import java.io.File

class CyclesTest {
    val target=Target("A < B & C",315.0,-12.25)
    private val filters=mapOf(1 to "Red",2 to "Green",3 to "Blue",4 to "Luminance",5 to "H_Alpha",6 to "SII",7 to "OIII")
    private fun row(n:Int)=Step(id=n.toLong(),name=target.name,ra=target.ra,dec=target.dec,seconds=2.25,total=2,filter=n,
        settings="frameType=LIGHT;gap=0.1;cycles=3;series=01234567-0123-4abc-89ab-0123456789ab;pipeline=Track,Align")
    @Test fun cyclesAndRecovery() {
        val rows=(1..3).map(::row).toMutableList()
        val order=mutableListOf<Int>()
        while(true) {
            val job=rows.nextJobs(0).firstOrNull()?:break
            order+=job.filter
            rows[job.filter-1]=job.copy(done=job.done+1)
            check(order.size<=18)
        }
        assertEquals(List(3) { listOf(1,1,2,2,3,3) }.flatten(),order)
        val loop=row(1).copy(settings="cycles=0;stopAt=2027-05-01T12:00:00Z",done=400)
        val deadline=scheduleTime("2027-05-01T12:00:00Z")
        assertTrue(loop.remaining(deadline-2250))
        assertFalse(loop.remaining(deadline-2249))
        assertTrue(loop.copy(pending=true).remaining(deadline))
        assertEquals(deadline,scheduleTime("2027-05-01 20:00",ZoneId.of("Asia/Shanghai")))
        assertTrue(runCatching { scheduleTime("2026-11-01 01:30",ZoneId.of("America/New_York")) }.isFailure)
    }
    @Test fun rotate() {
        assertEquals(22.0,rotationCommand(20.0,359.0,1.0,false,10.0),.0001)
        assertEquals(18.0,rotationCommand(20.0,359.0,1.0,true,10.0),.0001)
        assertTrue(runCatching { rotationCommand(359.0,359.0,1.0,false,10.0) }.isFailure)
        assertTrue(runCatching { rotationCommand(12.0,0.0,30.0,false,15.0) }.isFailure)
        assertEquals(90.0,Plate(0.0,-.01,.01,0.0).angle(),.001)
    }
    @Test fun zipRoundTrip() {
        val jobs=listOf(row(1),row(2),row(3),row(1).copy(name="别名",settings="frameType=LIGHT;moonMax=2;skyPA=20;gap=0.2;startAt=2027-02-01T02:00:00Z;stopAt=2027-02-01T02:15:00Z;cycles=0"))
        val data=schedulePack(jobs,filters,"/Users/观测/计划 & 照片",setOf("Track"))
        val files=unpackSchedule(data.inputStream())
        assertEquals(3,files.size)
        val xml=files.getValue("STRATUM.esl").decodeToString()
        assertTrue(xml.contains("/Users/观测/计划 &amp; 照片/Sequence-001.esq"))
        val result=readPlan(files,target,filters)
        assertEquals(jobs.map { it.target() },result.map { it.target() })
        assertEquals(listOf(6,6,6,null),result.map { it.planned() })
        assertEquals("Track,Align",result.first().recipe()["pipeline"])
        assertEquals("0.1",result.first().recipe()["gap"])
        assertEquals("20",result.last().recipe()["skyPA"])
        assertEquals("2027-02-01T02:15:00Z",result.last().recipe()["stopAt"])
        assertTrue(runCatching { readPlan(files-"Sequence-001.esq",target,filters) }.isFailure)
    }
    @Test fun everyKstarsSchedule() {
        val root=System.getenv("STRATUM_EKOS")
        org.junit.Assume.assumeNotNull(root)
        val schedules=File(requireNotNull(root)).listFiles()!!.filter { it.extension=="esl" }
        assertEquals(9,schedules.size)
        for(file in schedules) {
            val entries=readSchedule(file.inputStream(),120.0)
            val data=entries.map { it.sequence }.distinct().associateWith { File(root,it).readBytes() }+(file.name to file.readBytes())
            val original=readPlan(data,target,filters,120.0)
            val restored=readPlan(unpackSchedule(schedulePack(original,filters,"/tmp/Ekos",emptySet()).inputStream()),target,filters)
            assertEquals(original.size,restored.size)
            for((a,b) in original.zip(restored)) {
                assertEquals(a.name,b.name)
                assertEquals(a.ra,b.ra,1e-7)
                assertEquals(a.planned(),b.planned())
                assertEquals(a.filter,b.filter)
                assertEquals(a.recipe()["startAt"],b.recipe()["startAt"])
                assertEquals(a.recipe()["stopAt"],b.recipe()["stopAt"])
                assertEquals(a.recipe()["pipeline"],b.recipe()["pipeline"])
            }
        }
    }
}
