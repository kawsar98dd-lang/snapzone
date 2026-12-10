package com.nativeautoposter.pro.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeSmokeTest {
    @Test fun generatedJavaMatchesNativeVersion() { assertEquals("1.8.72", TdlibSession.smokeVersion()) }
    @Test fun realCredentialsAreLocked() { assertFalse(TdlibSession.REAL_AUTH_ACCEPTED) }
    @Test fun vaultCanReopenSameKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = NativeVault(context).databaseKey()
        val second = NativeVault(context).databaseKey()
        try { assertEquals(32, first.size); assertArrayEquals(first, second) }
        finally { first.fill(0); second.fill(0) }
    }
}
