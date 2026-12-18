package sky.stratum

import java.io.File
import java.nio.file.Files
import org.junit.*
import org.junit.Assert.*

class MasterDeletionTest {
    private val root=Files.createTempDirectory("master-test").toFile()
    private val masters=File(root,"masters").apply{mkdirs()}
    private val f=File(masters,"a.fits").apply{writeText("first")}
    private val meta=File(masters,"a.json").apply{writeText("{}")}
    private val other=File(masters,"b.fits").apply{writeText("second")}
    private val record=File(masters,"b.json").apply{writeText("{}")}
    private val project=File(root,"project").apply{mkdirs()}
    @After fun cleanup(){root.deleteRecursively()}

    @Test fun versionOnly(){
        val raw=File(root,"source.fits").apply{writeText("original")}
        meta.writeText("""{"names":["source.fits"],"deps":["b.fits"]}""")
        val approval=inspectMaster(root,f)
        assertTrue(approval.projects.isEmpty()&&approval.dependents.isEmpty())
        assertTrue(f.exists()&&meta.exists())
        assertTrue(removeMasterVersion(root,approval))
        assertFalse(f.exists()||meta.exists())
        assertEquals("original",raw.readText())
        assertEquals("second",other.readText())
        assertTrue(record.exists())
        assertTrue(runCatching{removeMasterVersion(root,approval)}.isFailure)
    }

    @Test fun tracksDependenciesAndHistory(){
        record.writeText("""{"deps":["a.fits"]}""")
        val result=File(project,"result.cal.json").apply{writeText("""{"masters":["a.fits"]}""")}
        File(project,"calibration.json").writeText("""["a.fits"]""")
        File(root,"old").apply{mkdirs()}.resolve("project.json").writeText(" ".repeat(16382)+"""{"used31":"a.fits"}""")
        val approval=inspectMaster(root,f)
        assertEquals(setOf("project","old"),approval.projects)
        assertEquals(setOf("b"),approval.dependents)
        assertTrue(removeMasterVersion(root,approval))
        assertTrue(result.isFile&&record.isFile&&other.isFile)
    }

    @Test fun staleConfirmation(){
        val approval=inspectMaster(root,f)
        File(project,"calibration.json").writeText("""["a.fits"]""")
        assertTrue(runCatching{removeMasterVersion(root,approval)}.isFailure)
        val revised=inspectMaster(root,f)
        f.appendText("changed")
        assertTrue(runCatching{removeMasterVersion(root,revised)}.isFailure)
        assertTrue(f.isFile&&meta.isFile)
    }

    @Test fun rejectsForeignFiles(){
        val outside=File(project,"a.fits").apply{writeText("other")}
        File(project,"a.json").writeText("{}")
        assertTrue(runCatching{inspectMaster(root,outside)}.isFailure)
        assertTrue(runCatching{inspectMaster(root,meta)}.isFailure)
        Files.createSymbolicLink(File(masters,"link.fits").toPath(),outside.toPath())
        File(masters,"link.json").writeText("{}")
        assertTrue(runCatching{inspectMaster(root,File(masters,"link.fits"))}.isFailure)
        assertTrue(outside.exists())
    }

    private val light=Entry31("l","l.fits",1,50,"",1,java.time.LocalDate.now().toString(),"M31",0,30.0,
        "L","Test","A","C","100","10",-5.0,shape="96×80×1",bin="1x1",roi="0,0",cfa="MONO")
    private val dark=light.copy(kind=1)
    private val version=Master31(f,dark,1,"NONE",listOf("d"),emptyList(),0)
    private fun plan(m:Master31,mode:FlatMode=FlatMode.AUTO,raw:List<Entry31> = emptyList())=
        resolve31(light,mode,raw,emptyList(),listOf(m),Life())

    @Test fun fileChecks(){
        assertEquals("SHORT",masterProblem(f,dark,1))
        val pixels=FloatArray(96*80+4)
        pixels[0]=96f;pixels[1]=80f;pixels[2]=1f
        f.outputStream().use{writePlane(Frame(pixels),it)}
        assertNull(masterProblem(f,dark,1))
        assertEquals("GEOMETRY",masterProblem(f,dark.copy(shape="96×80×3"),1))
        java.io.RandomAccessFile(f,"rw").use{it.seek(400);it.writeBytes("NCOMBINE= 3".padEnd(80))}
        assertEquals("RECORD",masterProblem(f,dark,1))
        java.io.RandomAccessFile(f,"rw").use{it.setLength(3000)}
        assertEquals("SHORT",masterProblem(f,dark,3))
        f.writeBytes(ByteArray(2880))
        assertEquals("HEADER",masterProblem(f,dark,1))
        assertTrue(f.delete())
        assertEquals("MISSING",masterProblem(f,dark,1))
        assertTrue(removeMasterVersion(root,inspectMaster(root,f)))
        assertFalse(meta.exists())
    }

    @Test fun checksAgreeWithMatching(){
        val ok=plan(version)
        assertEquals(version,ok.picks[1]?.master)
        assertEquals(Suitability(emptyList(),emptyList()),ok.checks[f])
        for(m in listOf(version.copy(source=dark.copy(temp=-4.0)),version.copy(problem="SHORT"),
            version.copy(source=dark.copy(device="B")))){
            val p=plan(m)
            assertTrue(p.checks.getValue(f).errors.isNotEmpty())
            assertNull(p.picks[1])
        }
        for(e in listOf(dark.copy(temp=null),dark.copy(night="2000-01-01"))){
            val p=plan(version.copy(source=e))
            assertTrue(p.checks.getValue(f).warnings.isNotEmpty())
            assertEquals(p.checks.getValue(f).warnings,p.picks[1]?.warnings)
        }
        val omitted=resolve31(light,FlatMode.AUTO,emptyList(),emptyList(),listOf(version),disabled=setOf(1))
        assertTrue(1 in omitted.blocked && f !in omitted.checks && 1 !in omitted.picks)
    }

    @Test fun checkAgainstFlatExposure(){
        val flat=light.copy(kind=3,id="flat",exposure=2.0)
        val df=version.copy(source=flat.copy(kind=4,id="df"))
        val p=plan(df,FlatMode.DARK_FLAT,listOf(flat))
        assertEquals(df,p.picks[4]?.master)
        assertTrue(p.checks.getValue(f).errors.isEmpty())
        val wrong=plan(df.copy(source=dark.copy(kind=4)),FlatMode.DARK_FLAT,listOf(flat))
        assertTrue(wrong.checks.getValue(f).errors.any{it.startsWith("EXP")})
        assertEquals(setOf(4),wrong.missing)
        val bias=plan(df,FlatMode.BIAS,listOf(flat))
        assertTrue(f !in bias.checks && !bias.needs(4))
        val conflict=plan(version.copy(source=flat,correction="DARKFLAT"),FlatMode.BIAS)
        assertTrue(conflict.checks.getValue(f).errors.any{it.startsWith("FLAT")})
    }
}
