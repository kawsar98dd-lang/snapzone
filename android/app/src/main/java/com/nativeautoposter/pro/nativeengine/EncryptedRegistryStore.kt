package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private metadata only, no Telegram credentials. Process-local CAS + authenticated atomic file.
 * Not a multi-process lock or rollback-proof store. Missing existing key/file fails closed.
 */
internal class EncryptedRegistryStore(context: Context, private val customer: UUID,
                                      private val license: UUID): RegistryStore {
    private val namespace = "$customer/$license"
    private val root = File(context.noBackupFilesDir, "native-registry-v1/$namespace")
    private val sessionRoot = File(context.noBackupFilesDir, "native-telegram-v2/$namespace")
    private val file = AtomicFile(File(root, "registry.bin"))
    private val alias = "nap-registry-v1-" + MessageDigest.getInstance("SHA-256")
        .digest(namespace.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    private val aad = "NAP/REGISTRY/1/$namespace".toByteArray(Charsets.UTF_8)
    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(): SecretKey = (keystore().getKey(alias,null) as? SecretKey) ?: error("STORAGE")
    private fun exists() = file.baseFile.exists() || File(root,"registry.bin.bak").exists()

    private fun readLocked(): RegistryState {
        if (!exists()) {
            check(!keystore().containsAlias(alias) && !sessionRoot.exists() &&
                !File(root,"registry.bin.new").exists()) { "STORAGE" }
            return RegistryState()
        }
        val bytes = file.openRead().use { it.readNBytesCompat(RegistryCodec.MAX_BYTES+30) }
        check(bytes.size in 30..RegistryCodec.MAX_BYTES+29 && bytes[0] == 1.toByte()) { "STORAGE" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(1,13)))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(bytes.copyOfRange(13,bytes.size))
        try { return RegistryCodec.decode(customer,license,plain) }
        finally { plain.fill(0); bytes.fill(0) }
    }
    // java.io.InputStream.readNBytes is not available on every supported Android API.
    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(512)
        while (result.size() < max) {
            val count = read(buffer,0,minOf(buffer.size,max-result.size()))
            if (count < 0) break
            if (count == 0) error("STORAGE")
            result.write(buffer,0,count)
        }
        return result.toByteArray()
    }
    override fun load(): RegistryState = synchronized(lock) { readLocked() }
    override fun replace(expected: RegistryState, next: RegistryState): Unit = synchronized(lock) {
        check(readLocked() == expected) { "STALE_REGISTRY" }
        RegistryCodec.validate(customer,license,next)
        check(root.isDirectory || root.mkdirs()) { "STORAGE" }
        val secret = if (exists()) key() else KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,secret); cipher.updateAAD(aad)
        check(cipher.iv.size == 12)
        val plain = RegistryCodec.encode(customer,license,next)
        val data = try { byteArrayOf(1) + cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
        try {
            val stream = file.startWrite()
            try { stream.write(data); stream.fd.sync(); file.finishWrite(stream) }
            catch (e: Exception) { file.failWrite(stream); throw e }
            check(readLocked() == next) { "STORAGE" }
        } finally { data.fill(0) }
    }
    companion object { private val lock = Any() }
}
