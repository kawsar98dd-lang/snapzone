package com.nativeautoposter.pro.nativeengine
import org.junit.Assert.*
import org.junit.Test
class ProjectLogoutEvidenceTest{
 @Test fun complete(){val t=ProjectLogoutEvidence();t.request();t.acknowledge(true);t.loggingOut();t.closed();assertTrue(t.confirmed())}
 @Test fun ordinaryClose(){val t=ProjectLogoutEvidence();t.closed();assertFalse(t.confirmed())}
 @Test fun ambiguous(){val t=ProjectLogoutEvidence();t.request();t.loggingOut();t.closed();assertFalse(t.confirmed())}
 @Test fun noProviderTransition(){val t=ProjectLogoutEvidence();t.request();t.acknowledge(true);t.closed();assertFalse(t.confirmed())}
 @Test fun invalidated(){val t=ProjectLogoutEvidence();t.request();t.acknowledge(true);t.loggingOut();t.invalidate();t.closed();assertFalse(t.confirmed())}
 @Test fun wrongResponse(){val t=ProjectLogoutEvidence();t.request();t.acknowledge(false);t.loggingOut();t.closed();assertFalse(t.confirmed())}
}
