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
    @Test fun unusedProofNeverCreatesOrDeletesVault() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".dev"))
        val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
        val vault=NativeVault(context,scope)
        val root=vault.database.parentFile!!
        assertTrue(vault.neverInitialized())
        assertFalse(root.exists())
        check(root.mkdirs())
        assertFalse(vault.neverInitialized())
        check(root.delete())
        vault.databaseKey().fill(0)
        assertFalse(vault.neverInitialized())
        assertTrue(File(root,"database-key.v1").exists())
    }
    @Test fun partialAndOversizedFilesFailClosedWithoutReplacingData() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".dev"))
        val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
        val vault=NativeVault(context,scope)
        val root=vault.database.parentFile!!
        check(root.mkdirs())
        val partial=File(root,"database-key.v1.new")
        val marker=byteArrayOf(1,2,3)
        partial.writeBytes(marker)
        assertTrue(runCatching{vault.databaseKey()}.isFailure)
        assertArrayEquals(marker,partial.readBytes())
        assertFalse(File(root,"database-key.v1").exists())
        check(partial.delete())
        vault.databaseKey().fill(0)
        val keyFile=File(root,"database-key.v1")
        val original=keyFile.readBytes()
        val oversized=ByteArray(62){1}
        try{
            keyFile.writeBytes(oversized)
            assertTrue(runCatching{vault.databaseKey()}.isFailure)
            assertArrayEquals(oversized,keyFile.readBytes())
        }finally{keyFile.writeBytes(original);original.fill(0)}
        val identityPartial=File(root,"account-id.v1.new")
        identityPartial.writeBytes(marker)
        assertTrue(runCatching{vault.boundId()}.isFailure)
        assertTrue(runCatching{vault.bind(42)}.isFailure)
        assertArrayEquals(marker,identityPartial.readBytes())
        assertFalse(File(root,"account-id.v1").exists())
    }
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
