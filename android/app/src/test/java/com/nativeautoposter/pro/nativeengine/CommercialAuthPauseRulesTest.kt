package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class CommercialAuthPauseRulesTest {
    @Test fun onlyIdleOtpOrPasswordMayPause(){
        for(stage in AuthStage.entries){
            val result=CommercialAuthPauseRules.deadline(stage,false,0,1000,200_000)
            if(stage in setOf(AuthStage.CODE,AuthStage.PASSWORD))assertEquals(91_000L,result)
            else assertNull(result)
        }
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.CODE,true,0,1000,200_000))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.CODE,false,1,1000,200_000))
    }
    @Test fun readyPauseOnlyForExplicitIdlePicker(){
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.READY,false,0,1000,200_000))
        assertEquals(91_000L,CommercialAuthPauseRules.deadline(AuthStage.READY,false,0,1000,200_000,true))
        assertEquals(11_000L,CommercialAuthPauseRules.deadline(AuthStage.READY,false,0,1000,10_000,true))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.READY,true,0,1000,200_000,true))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.READY,false,1,1000,200_000,true))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.CLOSING,false,0,1000,200_000,true))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.READY,false,0,1000,0,true))
    }
    @Test fun graceCannotExceedLeaseOrMonotonicBounds(){
        assertEquals(11_000L,CommercialAuthPauseRules.deadline(AuthStage.CODE,false,0,1000,10_000))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.CODE,false,0,1000,0))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.CODE,false,0,-1,1000))
        assertNull(CommercialAuthPauseRules.deadline(AuthStage.CODE,false,0,Long.MAX_VALUE,1000))
    }
    @Test fun expiredOrRevokedPauseNeverResumes(){
        assertTrue(CommercialAuthPauseRules.canResume(1000,999,true))
        assertFalse(CommercialAuthPauseRules.canResume(1000,1000,true))
        assertFalse(CommercialAuthPauseRules.canResume(1000,999,false))
        assertFalse(CommercialAuthPauseRules.canResume(null,0,true))
        assertFalse(CommercialAuthPauseRules.canResume(1000,-1,true))
    }
}
