package com.nativeautoposter.pro.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SavedApiConfigTest {
    @Test fun verifiedIdentityRequiredAndEncryptedConfigReopens() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".dev"))
        val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
        val vault=NativeVault(ctx,scope)
        val config=SavedApiConfig(12345,"a".repeat(32))
        assertNull(vault.savedApiConfig())
        assertTrue(runCatching{vault.saveApiConfig(config,42)}.isFailure)
        val k=vault.databaseKey(); k.fill(0)
        vault.bind(42)
        assertTrue(runCatching{vault.saveApiConfig(config,43)}.isFailure)
        vault.saveApiConfig(config,42)
        val read=NativeVault(ctx,scope).savedApiConfig()!!
        assertEquals(12345,read.apiId)
        assertEquals(config.apiHash,read.apiHash)
        val file=File(vault.database.parentFile!!,"api-config.v1")
        val original=file.readBytes()
        assertFalse(String(original,Charsets.ISO_8859_1).contains(config.apiHash))
        val bad=original.copyOf().apply{this[lastIndex]=(this[lastIndex].toInt() xor 1).toByte()}
        try {
            file.writeBytes(bad)
            assertTrue(runCatching{vault.savedApiConfig()}.isFailure)
            assertTrue(runCatching{vault.saveApiConfig(config,42)}.isFailure)
            assertArrayEquals(bad,file.readBytes())
        } finally { file.writeBytes(original); original.fill(0); bad.fill(0) }
        assertEquals(config.apiHash,vault.savedApiConfig()!!.apiHash)
    }
}
