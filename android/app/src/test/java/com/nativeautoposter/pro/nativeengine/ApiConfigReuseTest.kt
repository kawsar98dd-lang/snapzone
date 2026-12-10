package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class ApiConfigReuseTest {
    private val first=SavedApiConfig(12345,"a".repeat(32))
    private val own=SavedApiConfig(54321,"b".repeat(32))
    @Test fun newSlotCanReuseFirstConfiguration() {
        val choice=ApiConfigReuse.choose({null},{true},{first})!!
        assertSame(first,choice.config)
        assertTrue(choice.inherited)
        assertFalse(choice.toString().contains(first.apiHash))
    }
    @Test fun ownSavedConfigurationAlwaysWins() {
        val choice=ApiConfigReuse.choose({own},{error("must not evaluate")},{error("must not read first")})!!
        assertSame(own,choice.config)
        assertFalse(choice.inherited)
    }
    @Test fun previouslyBoundSlotNeverSilentlyChangesApiPair() {
        assertNull(ApiConfigReuse.choose({null},{false},{error("must not read first")}))
    }
    @Test fun noSavedCredentialsRequiresManualEntry() {
        assertNull(ApiConfigReuse.choose({null},{true},{null}))
    }
    @Test fun damagedLocalOrFirstVaultFailsClosed() {
        assertTrue(runCatching{ApiConfigReuse.choose({error("STORAGE")},{true},{first})}.isFailure)
        assertTrue(runCatching{ApiConfigReuse.choose({null},{true},{error("STORAGE")})}.isFailure)
    }
}
