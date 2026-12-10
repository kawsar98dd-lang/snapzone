package com.nativeautoposter.pro.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import android.content.pm.ApplicationInfo

@RunWith(AndroidJUnit4::class)
class NativeSmokeTest {
    @Test fun generatedJavaMatchesNativeVersion() { assertEquals("1.8.72", TdlibSession.smokeVersion()) }
    @Test fun realCredentialsAreLocked() {
        assertFalse(TdlibSession.REAL_AUTH_ACCEPTED)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.endsWith(".dev"))
        assertTrue(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val error = runCatching { TdlibSession(context) {}.start() }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertEquals("PILOT_LOCKED", error?.message)
        }
    }
    @Test fun vaultCanReopenSameKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = NativeVault(context).databaseKey()
        val second = NativeVault(context).databaseKey()
        try { assertEquals(32, first.size); assertArrayEquals(first, second) }
        finally { first.fill(0); second.fill(0) }
    }
    @Test fun corruptWrappedKeyIsRejectedWithoutReplacingIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".dev"))
        val key = NativeVault(context).databaseKey()
        val blob = File(context.noBackupFilesDir, "native-telegram-v1/database-key.v1")
        val original = blob.readBytes()
        val corrupted = original.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        try {
            blob.writeBytes(corrupted)
            assertTrue(runCatching { NativeVault(context).databaseKey() }.isFailure)
            assertArrayEquals(corrupted, blob.readBytes())
        } finally { blob.writeBytes(original); key.fill(0); original.fill(0); corrupted.fill(0) }
    }
}
