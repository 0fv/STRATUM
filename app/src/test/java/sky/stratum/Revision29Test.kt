package sky.stratum

import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class Revision29Test {
    @Test fun retryOnlyAfterAnAbortedExposure() = runBlocking {
        var attempts=0
        val retries=mutableListOf<Int>()
        val failure=runCatching {
            retryExposure<Unit>("review",{retries+=it}) {
                attempts++
                throw GuideAbort()
            }
        }.exceptionOrNull()
        assertEquals("review",failure?.message)
        assertEquals(4,attempts)
        assertEquals(listOf(1,2,3),retries)
        val local=retryExposure<Frame?>("review",{fail()}) {null}
        assertNull(local)
        val cancelled=runCatching {
            retryExposure<Unit>("review",{fail()}) {throw CancellationException("stop")}
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        attempts=0
        val blocked=runCatching {
            retryExposure<Unit>("review",{error("END")}) { attempts++; throw GuideAbort() }
        }.exceptionOrNull()
        assertEquals("END",blocked?.message)
        assertEquals(1,attempts)
    }

    @Test fun guideAbortCannotBecomeLocalSuccess() = runBlocking {
        var attempts=0
        var aborts=0
        var done=0
        val result=runCatching {
            retryExposure<Frame?>("review",{}) {
                attempts++
                monitorExposure({aborts++;true}) {
                    withTimeout(3000) { while(aborts<attempts)delay(10) }
                    null
                }
            }
            done++
        }
        assertTrue(result.isFailure)
        assertEquals(0,done)
        assertEquals(4,aborts)
        assertEquals(4,attempts)
        assertEquals("saved",monitorExposure({error("late abort")}) {"saved"})
    }

    @Test fun darkUsesTheSameChipAsGuidingAndRequiresConfirmedDark() {
        assertEquals("CCD2",exposureChannel(true,false,true).blob)
        assertEquals("GUIDER_EXPOSURE",exposureChannel(true,false,true).property)
        assertEquals(ExposureChannel.HEAD,exposureChannel(true,true,false))
        assertEquals(ExposureChannel.CCD,exposureChannel(true,false,false))
        assertEquals(ExposureChannel.CCD,exposureChannel(false,false,true))
        val dark=Prop("cam","GUIDER_FRAME_TYPE","Switch","Ok",mapOf("FRAME_DARK" to "On"),true)
        checkGuideType(dark,true)
        checkGuideType(null,false)
        assertThrows(IllegalArgumentException::class.java){checkGuideType(null,true)}
        assertThrows(IllegalArgumentException::class.java){checkGuideType(dark,false)}
        assertThrows(IllegalArgumentException::class.java){checkGuideType(dark.copy(state="Alert"),true)}
        assertThrows(IllegalArgumentException::class.java){checkGuideType(dark.copy(fields=mapOf("FRAME_LIGHT" to "On")),true)}
    }

    @Test fun headerUsesActiveJobAndManualReadback() {
        val job=Step(1,"T",0.0,0.0,2.0,10,3,settings="frameType=FLAT")
        val type=Prop("cam","CCD_FRAME_TYPE","Switch","Ok",mapOf("FRAME_DARK" to "On"),true)
        val slot=Prop("wheel","FILTER_SLOT","Number","Ok",mapOf("FILTER_SLOT_VALUE" to "2.0"),true)
        assertEquals(ExposureMetadata("FLAT",3,480.0),exposureMetadata(job,type,slot,"480"))
        assertEquals(ExposureMetadata("DARK",2,null),exposureMetadata(null,type,slot,""))
        assertEquals(ExposureMetadata("LIGHT",null,null),exposureMetadata(null,null,null,"-1"))
    }

    @Test fun legacyGradeAndStackLabels() {
        val old=Grade.defaults.take(56).toMutableList().apply {this[0]=5.0;this[55]=0.75}
        val restored=Grade.restore(old)
        assertEquals(old,restored.v.take(56))
        assertEquals(Grade.defaults.drop(56),restored.v.drop(56))
        assertEquals(Grade(),Grade.restore(null))
        val edited=restored.set(63,1.8)
        assertEquals(edited,Grade.restore(edited.v))
        assertEquals("Linear Fit",StackMethod.from(4).label)
        assertEquals("Median",StackMethod.from(3).label)
        assertEquals(StackMethod.WINSOR,StackMethod.from(99))
    }

    @Test fun rgbStackUsesChosenReferenceRegardlessOfInputOrder() {
        val dir=kotlin.io.path.createTempDirectory("rgb29").toFile()
        try {
            fun input(name:String,bg:Double):Shot {
                val file=File(dir,name)
                DataOutputStream(file.outputStream().buffered()).use { out->
                    val cards=listOf("SIMPLE  =                    T","BITPIX  =                  -32",
                        "NAXIS   =                    3","NAXIS1  =                   64",
                        "NAXIS2  =                   64","NAXIS3  =                    3","END")
                    out.writeBytes(cards.joinToString(""){it.padEnd(80)}.padEnd(2880))
                    repeat(3*64*64){out.writeFloat((bg+it%64).toFloat())}
                    out.write(ByteArray(2880-3*64*64*4%2880))
                }
                return Shot(Photo(name,0,file.length()),emptyList(),0,bg,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList())
            }
            val a=input("a.fits",100.0)
            val b=input("b.fits",200.0)
            for((i,order) in listOf(listOf(a,b),listOf(b,a)).withIndex()) {
                val frames=referenceFirst(order,b.id)
                assertSame(b,frames.first())
                val out=File(dir,"out$i.fits")
                val opts=doubleArrayOf(0.0,0.0,3.0,3.0,60.0,1.0,0.0)+
                    frames.flatMap {listOf(1.0,0.0,0.0,0.0,1.0,b.bg-it.bg)}
                val files=arrayOf(out.path,"","","","",*frames.map{File(dir,it.photo.name).path}.toTypedArray())
                assertNotNull(Native.reduce(files,opts){true})
                assertEquals(200f,Frame.load(out).data[4],.001f)
            }
        }finally{dir.deleteRecursively()}
    }
}
