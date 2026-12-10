package com.nativeautoposter.pro.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ScopedVaultTest {
    @Test fun independentKeysAndEncryptedIdentityWithSwapRejection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".dev"))
        val a = AccountScope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        val b = a.copy(slot=UUID.randomUUID())
        val va = NativeVault(context,a)
        val vb = NativeVault(context,b)
        val ka = va.databaseKey()
        val kb = vb.databaseKey()
        try {
            assertFalse(ka.contentEquals(kb))
            assertNotEquals(va.database.absolutePath,vb.database.absolutePath)
            assertArrayEquals(ka,NativeVault(context,a).databaseKey())
            va.bind(123456789L); vb.bind(987654321L)
            assertEquals(123456789L,NativeVault(context,a).boundId())
            assertEquals(987654321L,NativeVault(context,b).boundId())
            assertTrue(runCatching { va.bind(222L) }.isFailure)
            val rootA = va.database.parentFile!!
            val rootB = vb.database.parentFile!!
            for ((name,read) in listOf<Pair<String,()->Unit>>(
                "database-key.v1" to { NativeVault(context,b).databaseKey().fill(0) },
                "account-id.v1" to { NativeVault(context,b).boundId(); Unit }
            )) {
                val source = File(rootA,name)
                val target = File(rootB,name)
                val original = target.readBytes()
                try {
                    target.writeBytes(source.readBytes())
                    assertTrue(runCatching { read() }.isFailure)
                } finally { target.writeBytes(original); original.fill(0) }
            }
            assertArrayEquals(kb,NativeVault(context,b).databaseKey())
            assertEquals(987654321L,NativeVault(context,b).boundId())
        } finally { ka.fill(0); kb.fill(0) }
    }
}
