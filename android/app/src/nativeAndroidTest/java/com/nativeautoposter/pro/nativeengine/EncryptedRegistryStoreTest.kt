package com.nativeautoposter.pro.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedRegistryStoreTest {
    @Test fun reopenAndRejectCrossTenantCopyAndTampering() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".dev"))
        val c = UUID.randomUUID(); val l = UUID.randomUUID(); val b = UUID.randomUUID()
        val p = SlotPolicy(c,l,1,5,100,true)
        val r = AccountRegistry(c,l,EncryptedRegistryStore(ctx,c,l))
        assertTrue(r.applyPolicy(p))
        val a = r.reserve(1)!!.scope
        assertTrue(r.verifyIdentity(a,42,1))
        val reopened = AccountRegistry(c,l,EncryptedRegistryStore(ctx,c,l))
        assertFalse(reopened.canOperate(a,1))
        assertTrue(reopened.applyPolicy(p))
        assertTrue(reopened.verifyIdentity(a,42,1))
        val other = AccountRegistry(b,l,EncryptedRegistryStore(ctx,b,l))
        assertTrue(other.applyPolicy(p.copy(customer=b)))
        val f = File(ctx.noBackupFilesDir,"native-registry-v1/$c/$l/registry.bin")
        val g = File(ctx.noBackupFilesDir,"native-registry-v1/$b/$l/registry.bin")
        val original = g.readBytes()
        try {
            g.writeBytes(f.readBytes())
            assertTrue(runCatching { EncryptedRegistryStore(ctx,b,l).load() }.isFailure)
            assertArrayEquals(f.readBytes(),g.readBytes())
            val corrupt = original.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            g.writeBytes(corrupt)
            assertTrue(runCatching { EncryptedRegistryStore(ctx,b,l).load() }.isFailure)
            assertArrayEquals(corrupt,g.readBytes())
            assertTrue(g.delete())
            assertTrue(runCatching { EncryptedRegistryStore(ctx,b,l).load() }.isFailure)
        } finally { g.writeBytes(original); original.fill(0) }
    }
}
