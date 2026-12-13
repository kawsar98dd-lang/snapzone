package com.nativeautoposter.pro.nativeengine
import org.junit.Assert.*
import org.junit.Test
class CommercialForwardRulesTest{
    private val source=ForwardChoice(-100,123,ForwardKind.PHOTO,1800000000,0)
    @Test fun singleDistinctDestination(){
        assertFalse(CommercialForwardRules.valid(source,-100,0,1800000000))
        assertFalse(CommercialForwardRules.valid(source,0,0,1800000000))
        assertTrue(CommercialForwardRules.valid(source,-200,0,1800000000))
        assertFalse(CommercialForwardRules.valid(source,-200,1800000001,1800000000))
    }
    @Test fun onceRequiresOwnedDestinationAndExplicitScheduleGate(){
        val now=1800000000L
        val at=(now+300).toInt()
        assertTrue(CommercialForwardRules.admission(source,-200,at,now,true,true))
        assertFalse(CommercialForwardRules.admission(source,-200,at,now,false,true))
        assertFalse(CommercialForwardRules.admission(source,-200,at,now,true,false))
        assertFalse(CommercialForwardRules.admission(source,-100,at,now,true,true))
        assertFalse(CommercialForwardRules.admission(source,-200,(now+299).toInt(),now,true,true))
        assertFalse(CommercialForwardRules.admission(source,-200,(now+604801).toInt(),now,true,true))
        assertTrue(CommercialForwardRules.admission(source,-200,0,now,true,false))
        assertFalse(CommercialForwardRules.admission(source,-200,0,now,false,false))
    }
    @Test fun contentEntitlementMapping(){
        assertEquals(CommercialOperation.PHOTO,CommercialForwardRules.operation(ForwardKind.PHOTO,0))
        assertEquals(CommercialOperation.ONCE_VIDEO,CommercialForwardRules.operation(ForwardKind.VIDEO,1800000300))
        assertEquals(CommercialOperation.TEXT,CommercialForwardRules.operation(ForwardKind.TEXT,0))
    }
}
