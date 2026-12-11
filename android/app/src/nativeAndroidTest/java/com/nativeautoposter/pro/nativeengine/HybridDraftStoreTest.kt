package com.nativeautoposter.pro.nativeengine
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.*
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class HybridDraftStoreTest{
    @Test fun atomicScopedDraftAndStaleRevision(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".dev"))
        val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
        val store=HybridDraftStore(context,scope,42)
        val plan=HybridPlan(UUID.randomUUID(),scope,42,-100,HybridCadence.DAILY,null,LocalTime.of(9,0),ZoneId.of("Asia/Dhaka"),1,false,1800000000)
        val draft=HybridDraftRules.create(plan)
        assertNull(store.load())
        store.replace(null,draft)
        assertEquals(draft,HybridDraftStore(context,scope,42).load())
        val paused=HybridDraftRules.transition(draft,1,HybridDraftState.PAUSED)
        store.replace(draft,paused)
        assertTrue(runCatching{store.replace(draft,paused)}.isFailure)
        assertEquals(paused,store.load())
        assertTrue(runCatching{HybridDraftStore(context,scope,43).load()}.isFailure)
        assertNull(HybridDraftStore(context,scope.copy(slot=UUID.randomUUID()),42).load())
    }
}
