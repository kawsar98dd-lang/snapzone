package com.nativeautoposter.pro.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.math.BigInteger
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CommercialEnrollmentStoreTest {
    @Test fun realKeystorePendingBindingProofAndCorruption(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="com.nativeautoposter.pro.dev")
        val root=File(context.noBackupFilesDir,"commercial-enrollment-v1")
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val aliases=listOf("nap-commercial-device-sign-v1","nap-commercial-binding-wrap-v1")
        // Never delete pre-existing state, even in debug; require a clean test installation.
        check(!root.exists()&&aliases.none{ks.containsAlias(it)})
        try{
            val store=CommercialEnrollmentStore(context)
            assertNull(store.loadExisting())
            val initial=store.initialize()
            assertEquals(initial,CommercialEnrollmentStore(context).load())
            val spki=store.publicKey(initial)
            assertEquals(initial.fingerprint,CommercialDeviceProof.fingerprint(spki))
            val proof=CommercialDeviceProof.recovery(initial.device,initial.fingerprint,ByteArray(32),1800000000L)
            val raw=store.sign(initial,proof)
            fun scalar(bytes:ByteArray):ByteArray{
                val value=BigInteger(1,bytes).toByteArray()
                return byteArrayOf(2,value.size.toByte())+value
            }
            val ints=scalar(raw.copyOfRange(0,32))+scalar(raw.copyOfRange(32,64))
            val der=byteArrayOf(48,ints.size.toByte())+ints
            val publicKey=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
            assertTrue(Signature.getInstance("SHA256withECDSA").run{initVerify(publicKey);update(proof);verify(der)})
            val pending=store.markPending(initial)
            assertTrue(CommercialEnrollmentStore(context).load().pending)
            assertTrue(runCatching{store.markPending(initial)}.isFailure)
            val binding=LicenseBinding(UUID.randomUUID(),UUID.randomUUID(),initial.device,initial.fingerprint)
            assertTrue(runCatching{store.bind(pending,binding.copy(device=UUID.randomUUID()))}.isFailure)
            store.bind(pending,binding)
            assertEquals(binding,CommercialEnrollmentStore(context).load().binding)
            assertTrue(runCatching{store.bind(pending,binding)}.isFailure)
            val file=File(root,"binding.bin")
            val original=file.readBytes()
            try{
                val altered=original.copyOf();altered[altered.lastIndex]=(altered.last().toInt() xor 1).toByte()
                file.writeBytes(altered)
                assertTrue(runCatching{store.loadExisting()}.isFailure)
                assertTrue(runCatching{store.initialize()}.isFailure)
            }finally{file.writeBytes(original)}
            assertEquals(binding,store.load().binding)
        }finally{
            // Only test-created data, exact ephemeral debug package checked above.
            root.deleteRecursively()
            aliases.forEach{if(ks.containsAlias(it))ks.deleteEntry(it)}
        }
    }
}
