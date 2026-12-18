package sky.stratum
import java.io.File
import org.junit.Test
class Fix325Test {
    private val target=Target("M31",10.0,41.0)
    @Test fun ekos(){
        fun esq(extra:String)=readSequence(("<SequenceQueue version='2.6'><Job><Type>Flat</Type><Exposure>2</Exposure><Count>3</Count><Calibration>"+extra+"<FlatDuration dark='false'><Type>Manual</Type></FlatDuration></Calibration></Job></SequenceQueue>").byteInputStream(),target,emptyMap()).single()
        val basic=esq("")
        for(extra in listOf("<PreMountPark>True</PreMountPark>","<PreDomePark>True</PreDomePark>","<FlatSource><Type>Wall</Type><Az>100</Az><Alt>15</Alt></FlatSource>","<PreAction><Type>4</Type></PreAction>","<PreAction><Type>8</Type></PreAction>")){
            check(runCatching{esq(extra)}.isFailure)
        }
        val limited=basic.copy(settings="pipeline=Track,Guide;HFRDeviation=1.2;HFRCheckThreshold=10;HFRCheckFrames=1;HFRCheckAlgorithm=1;GuideDeviation=3;gain=20")
        check(limited.recipe().conflictingLimits()==ekosHfrFields.toSet())
        check(limited.withoutConflictingLimits().recipe()["GuideDeviation"]=="3")
        val f=basic.copy(settings="frameType=FLAT;gain=100;bin=1;sensorFormat=RAW16;flatADU=28000;flatTol=500;skyFlat=1;encoding=FITS")
        for(s in listOf(f,f.copy(settings=f.settings.replace("500;skyFlat=1","1")),f.copy(settings=f.settings.replace("FITS","RAW")),f.copy(settings=f.settings.replace("RAW16","RAW8"))))
            check(outstanding31(listOf(f), listOf(s)).sumOf{it.total}==if(s==f)0 else 3)
        val rows=f.copy(total=9999).darkFlatPairs(List(10001){2.0})
        check(outstanding31(rows,emptyList()).sumOf{it.total}==10001)
        check(outstanding31(rows,rows.take(1)).sumOf{it.total}==2)
    }
    @Test fun scriptInputs(){
        val r="register light\nstack r_light rej 3 3"
        check(parseProcessingScript(r).excluded==setOf(1,3))
        check(runCatching{parseProcessingScript("calibrate light -dark=d\n"+r)}.isFailure)
        check(runCatching{parseProcessingScript(r.replace("r_light","r_pp_light"))}.isFailure)
    }
}
