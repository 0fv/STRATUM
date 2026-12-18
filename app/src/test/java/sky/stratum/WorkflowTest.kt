package sky.stratum
import org.junit.Assert.*
import org.junit.Test

class WorkflowTest {
    private val row=Step(1,"M45",56.0,24.0,15.0,20,4,settings="frameType=LIGHT;bin=2;gap=5;iso=800;temp=-10;roi=0,0,100,100;offset=12;moonMin=30")
    @Test fun templatesKeepCameraSettingsAndDropOnlyIncompatibleFields(){
        val draft=JobDraft(row)
        draft.applyBuiltin("LIGHT","120","20")
        assertEquals(row.copy(id=0,seconds=120.0).recipe(),draft.draft(row.target()).recipe())
        assertEquals(4,draft.draft(row.target()).filter)
        draft.applyBuiltin("FLAT","1","30")
        assertEquals("",draft["moonMin"])
        draft["flatADU"]="12345"
        draft.applyBuiltin("LIGHT","15","20")
        assertEquals("",draft["flatADU"])
        assertEquals("800",draft["iso"])
        assertEquals("4",draft["slot"])
    }
    @Test fun editingOneRowDoesNotChangeTheSourceOrAnotherDraft(){
        val before=JobDraft(row)
        val edit=JobDraft(row)
        edit["exp"]="30"
        edit.batch(mapOf("iso" to "", "gain" to "240"))
        assertEquals(30.0,edit.draft(row.target()).seconds,0.0)
        assertEquals(15.0,before.draft(row.target()).seconds,0.0)
        assertEquals("800",before["iso"])
        assertEquals("800",row.recipe()["iso"])
    }
    @Test fun waitingIsPerGapAndNeedsConfirmedParking(){
        val gap=ParkedWait(10.0)
        val minute=60_000_000_000L
        assertEquals(0L,ParkedWait(0.0).remainingMs(true,0))
        assertEquals(0L,gap.remainingMs(false,0))
        assertEquals(600000L,gap.remainingMs(true,minute))
        assertEquals(1000L,gap.remainingMs(true,11*minute-1_000_000_000L))
        assertEquals(0L,gap.remainingMs(true,11*minute))
        gap.resumeWork()
        assertEquals(600000L,gap.remainingMs(true,31*minute))
        assertEquals(300000L,gap.remainingMs(true,36*minute))
        assertEquals(0L,gap.remainingMs(false,37*minute))
    }
    @Test fun startGateExplainsEveryBlock(){
        fun reason(online:Boolean=true,busy:Boolean=false,guiding:Boolean=false,pending:Boolean=false,work:Boolean=true)=
            planBlock(online,busy,guiding,pending,work)
        assertNull(reason())
        assertEquals(PlanBlock.OFFLINE,reason(online=false))
        assertEquals(PlanBlock.BUSY,reason(busy=true))
        assertEquals(PlanBlock.GUIDING,reason(guiding=true))
        assertEquals(PlanBlock.UNKNOWN,reason(pending=true))
        assertEquals(PlanBlock.EMPTY,reason(work=false))
    }
}
