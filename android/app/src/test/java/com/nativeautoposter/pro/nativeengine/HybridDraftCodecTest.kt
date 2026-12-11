package com.nativeautoposter.pro.nativeengine
import java.time.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class HybridDraftCodecTest{
    private val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    private val plan=HybridPlan(UUID.randomUUID(),scope,42,-100,HybridCadence.WEEKLY,DayOfWeek.FRIDAY,LocalTime.of(9,0),ZoneId.of("Asia/Dhaka"),1,true,1800000000)
    private val draft=HybridDraftRules.create(plan)
    @Test fun roundTripAlwaysDisabled(){
        assertFalse(draft.plan.enabled)
        assertEquals(draft,HybridDraftCodec.decode(scope,42,HybridDraftCodec.encode(draft)))
        assertNull(HybridSchedulerRules.next(draft.plan,1799990000))
        assertTrue(runCatching{HybridDraft(plan,HybridDraftState.DRAFT)}.isFailure)
    }
    @Test fun rejectsScopeAndCorruption(){
        val bytes=HybridDraftCodec.encode(draft)
        assertTrue(runCatching{HybridDraftCodec.decode(scope.copy(slot=UUID.randomUUID()),42,bytes)}.isFailure)
        assertTrue(runCatching{HybridDraftCodec.decode(scope,43,bytes)}.isFailure)
        assertTrue(runCatching{HybridDraftCodec.decode(scope,42,bytes+byteArrayOf(0))}.isFailure)
        assertTrue(runCatching{HybridDraftCodec.decode(scope,42,bytes.copyOf(8))}.isFailure)
    }
    @Test fun editPauseAndCancelRequireExactRevision(){
        val paused=HybridDraftRules.transition(draft,1,HybridDraftState.PAUSED)
        val edited=HybridDraftRules.edit(paused,2,paused.plan.copy(time=LocalTime.of(10,0),revision=3))
        assertEquals(HybridDraftState.PAUSED,edited.state)
        assertEquals(3L,edited.plan.revision)
        assertTrue(runCatching{HybridDraftRules.edit(paused,1,edited.plan)}.isFailure)
        assertTrue(runCatching{HybridDraftRules.edit(paused,2,edited.plan.copy(chatId=-101))}.isFailure)
        val cancelled=HybridDraftRules.transition(edited,3,HybridDraftState.CANCELLED)
        assertTrue(runCatching{HybridDraftRules.transition(cancelled,4,HybridDraftState.DRAFT)}.isFailure)
        assertEquals(cancelled,HybridDraftCodec.decode(scope,42,HybridDraftCodec.encode(cancelled)))
        val replacement=cancelled.plan.copy(id=UUID.randomUUID(),chatId=-101,revision=5)
        val fresh=HybridDraftRules.startNew(cancelled,4,replacement)
        assertEquals(HybridDraftState.DRAFT,fresh.state)
        assertFalse(fresh.plan.enabled)
        assertTrue(runCatching{HybridDraftRules.startNew(cancelled,3,replacement)}.isFailure)
        assertTrue(runCatching{HybridDraftRules.startNew(cancelled,4,replacement.copy(id=cancelled.plan.id))}.isFailure)
        assertTrue(runCatching{HybridDraftRules.startNew(edited,3,replacement)}.isFailure)
    }
}
