package com.nativeautoposter.pro.nativeengine

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OwnerPostRulesTest {
    private val initial=OwnerPostRecord(UUID.randomUUID(),42,-100,OwnerPostState.IN_FLIGHT)
    @Test fun blankAndOversizeAreRejected(){
        assertFalse(OwnerPostRules.validText("  "))
        assertFalse(OwnerPostRules.validText("a".repeat(4097)))
        assertFalse(OwnerPostRules.validText("x\u0000"))
        assertTrue(OwnerPostRules.validText("পরীক্ষা"))
    }
    @Test fun unresolvedAttemptSurvivesRoundTripAndBlocksAnother(){
        val restored=OwnerPostRules.decode(OwnerPostRules.encode(initial))
        assertEquals(initial,restored)
        assertFalse(OwnerPostRules.canStart(restored))
    }
    @Test fun onlyExactReceiptCanFinish(){
        assertTrue(runCatching{OwnerPostRules.finish(initial,UUID.randomUUID(),42,-100,OwnerPostState.SENT,1)}.isFailure)
        assertTrue(runCatching{OwnerPostRules.finish(initial,initial.attempt,43,-100,OwnerPostState.SENT,1)}.isFailure)
        assertTrue(runCatching{OwnerPostRules.finish(initial,initial.attempt,42,-101,OwnerPostState.SENT,1)}.isFailure)
        val sent=OwnerPostRules.finish(initial,initial.attempt,42,-100,OwnerPostState.SENT,5)
        assertEquals(5L,sent.messageId)
        assertTrue(OwnerPostRules.canStart(sent))
        assertTrue(runCatching{OwnerPostRules.finish(sent,initial.attempt,42,-100,OwnerPostState.FAILED,0)}.isFailure)
    }
    @Test fun invalidStoredStateRejected(){
        assertTrue(runCatching{OwnerPostRules.decode(OwnerPostRules.encode(initial)+byteArrayOf(0))}.isFailure)
        assertTrue(runCatching{initial.copy(state=OwnerPostState.SENT)}.isFailure)
    }
}
