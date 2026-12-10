package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate from the legacy workspace. An invalid key never wipes data or creates a replacement key. */
internal class NativeVault(context: Context) {
    private val root = File(context.noBackupFilesDir, "native-telegram-v1")
    val database = File(root, "database")
    val files = File(root, "media")
    private val alias = "nap-native-telegram-wrap-v1"
    private val blob = AtomicFile(File(root, "database-key.v1"))
    private val binding = AtomicFile(File(root, "account-id.v1"))
    private val aad = "NAP/TDLIB/DBKEY/1".toByteArray(Charsets.UTF_8)
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(existing: Boolean): SecretKey {
        val ks = store()
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        check(!existing && !database.exists() && !files.exists() && !binding.baseFile.exists()) { "STORAGE" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    @Synchronized fun databaseKey(): ByteArray {
        check(root.isDirectory || root.mkdirs())
        val exists = blob.baseFile.exists() || File(root, "database-key.v1.bak").exists()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (exists) {
            val bytes = blob.readFully()
            check(bytes.size == 61 && bytes[0] == 1.toByte()) { "STORAGE" }
            cipher.init(Cipher.DECRYPT_MODE, key(true), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            cipher.updateAAD(aad)
            return cipher.doFinal(bytes.copyOfRange(13, bytes.size)).also { check(it.size == 32) }
        }
        check(!database.exists() && !files.exists() && !binding.baseFile.exists()) { "STORAGE" }
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key(false)); cipher.updateAAD(aad)
            check(cipher.iv.size == 12)
            val encoded = byteArrayOf(1) + cipher.iv + cipher.doFinal(secret)
            val stream = blob.startWrite()
            try { stream.write(encoded); blob.finishWrite(stream) } catch (e: Exception) { blob.failWrite(stream); throw e }
            return secret
        } catch (e: Exception) { secret.fill(0); throw e }
    }
    @Synchronized fun boundId(): Long? {
        if (!binding.baseFile.exists() && !File(root, "account-id.v1.bak").exists()) return null
        return binding.readFully().toString(Charsets.UTF_8).toLong().also { check(it > 0) }
    }
    @Synchronized fun bind(id: Long) {
        check(id > 0)
        val old = boundId(); check(old == null || old == id)
        if (old != null) return
        val stream = binding.startWrite()
        try { stream.write(id.toString().toByteArray(Charsets.UTF_8)); binding.finishWrite(stream) } catch (e: Exception) { binding.failWrite(stream); throw e }
    }
}
