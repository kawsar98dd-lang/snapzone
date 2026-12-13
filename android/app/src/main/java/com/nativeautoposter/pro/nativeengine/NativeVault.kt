package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate from the legacy workspace. An invalid key never wipes data or creates a replacement key. */
internal class NativeVault(context: Context, scope: AccountScope? = null, private val project: String? = null) {
    init { require(project==null||(scope!=null&&ProjectLicenseProtocol.validProject(project))) }
    private val namespace=scope?.let{if(project==null)it.namespace() else "$project/${it.namespace()}"}
    private val root = File(context.noBackupFilesDir, if (scope == null) "native-telegram-v1" else if(project==null) "native-telegram-v2/" + namespace else "native-telegram-project-v2/" + namespace)
    val database = File(root, "database")
    val files = File(root, "media")
    private val alias = if (scope == null) "nap-native-telegram-wrap-v1" else "nap-native-v2-" +
        MessageDigest.getInstance("SHA-256").digest(checkNotNull(namespace).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    private val blob = AtomicFile(File(root, "database-key.v1"))
    private val binding = AtomicFile(File(root, "account-id.v1"))
    private val apiConfig = AtomicFile(File(root, "api-config.v1"))
    private val aad = (if (scope == null) "NAP/TDLIB/DBKEY/1" else "NAP/TDLIB/DBKEY/2/" + namespace).toByteArray(Charsets.UTF_8)
    private val scoped = scope != null
    private val identityAad = aad + "/IDENTITY".toByteArray(Charsets.UTF_8)
    private val configAad = aad + "/API_CONFIG/1".toByteArray(Charsets.UTF_8)
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun exists(file:AtomicFile)=file.baseFile.exists()||File(root,file.baseFile.name+".bak").exists()
    private fun requireNoPartial(file:AtomicFile) {
        check(!File(root,file.baseFile.name+".new").exists()) { "STORAGE" }
    }
    private fun readBounded(file:AtomicFile,max:Int):ByteArray {
        require(max>0)
        return file.openRead().use{input->
            val data=ByteArray(max+1)
            var count=0
            while(count<data.size){
                val n=input.read(data,count,data.size-count)
                if(n<0)break
                check(n>0) { "STORAGE" };count+=n
            }
            check(count in 1..max) { "STORAGE" }
            data.copyOf(count)
        }
    }
    private fun key(existing: Boolean): SecretKey {
        val ks = store()
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        check(!existing && !database.exists() && !files.exists() && !exists(binding) && !exists(apiConfig)) { "STORAGE" }
        requireNoPartial(blob);requireNoPartial(binding);requireNoPartial(apiConfig)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    /** Only available after the project-scoped Telegram identity has been bound. */
    fun projectPostStore(account:Long):ProjectPostStore = synchronized(lock){
        check(namespace!=null&&project!=null&&boundId()==account)
        ProjectPostStore(root,account)
    }
    fun projectMediaDirectory(account:Long):File = synchronized(lock){
        check(namespace!=null&&project!=null&&boundId()==account)
        File(root,"project-post-stage-v1")
    }
    /** Absence must be positively established. An empty directory, dangling link,
     * unreadable path or orphan Keystore key is NOT an unused vault. Read only. */
    fun neverInitialized():Boolean = synchronized(lock) {
        scoped&&java.nio.file.Files.notExists(root.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)&&!store().containsAlias(alias)
    }
    fun databaseKey(): ByteArray = synchronized(lock) {
        check(root.isDirectory || root.mkdirs())
        val exists = exists(blob)
        if(!exists)requireNoPartial(blob)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (exists) {
            val bytes = readBounded(blob,61)
            check(bytes.size == 61 && bytes[0] == 1.toByte()) { "STORAGE" }
            cipher.init(Cipher.DECRYPT_MODE, key(true), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            cipher.updateAAD(aad)
            return cipher.doFinal(bytes.copyOfRange(13, bytes.size)).also { check(it.size == 32) }
        }
        check(!database.exists() && !files.exists() && !exists(binding) && !exists(apiConfig)) { "STORAGE" }
        requireNoPartial(binding);requireNoPartial(apiConfig)
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key(false)); cipher.updateAAD(aad)
            check(cipher.iv.size == 12)
            val encoded = byteArrayOf(1) + cipher.iv + cipher.doFinal(secret)
            val stream = blob.startWrite()
            try { stream.write(encoded); stream.fd.sync(); blob.finishWrite(stream) } catch (e: Exception) { blob.failWrite(stream); throw e }
            return secret
        } catch (e: Exception) { secret.fill(0); throw e }
    }
    fun boundId(): Long? = synchronized(lock) {
        if (!exists(binding)) {
            requireNoPartial(binding)
            return null
        }
        val bytes = readBounded(binding,if(scoped)37 else 20)
        val plain = if (!scoped) bytes else {
            check(bytes.size == 37 && bytes[0] == 2.toByte()) { "STORAGE" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(true), GCMParameterSpec(128, bytes.copyOfRange(1,13)))
            cipher.updateAAD(identityAad)
            cipher.doFinal(bytes.copyOfRange(13,bytes.size))
        }
        try {
            return (if (scoped) java.nio.ByteBuffer.wrap(plain).long else plain.toString(Charsets.UTF_8).toLong()).also { check(it > 0) }
        } finally { plain.fill(0) }
    }
    fun bind(id: Long): Unit = synchronized(lock) {
        check(id > 0)
        val old = boundId(); check(old == null || old == id)
        if (old != null) return
        val data = if (!scoped) id.toString().toByteArray(Charsets.UTF_8) else {
            check(blob.baseFile.exists()) { "STORAGE" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(true)); cipher.updateAAD(identityAad)
            check(cipher.iv.size == 12)
            val plain = java.nio.ByteBuffer.allocate(8).putLong(id).array()
            try { byteArrayOf(2) + cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
        }
        val stream = binding.startWrite()
        try { stream.write(data); stream.fd.sync(); binding.finishWrite(stream) } catch (e: Exception) { binding.failWrite(stream); throw e }
        finally { data.fill(0) }
    }
    private fun configExists() = apiConfig.baseFile.exists() || File(root,"api-config.v1.bak").exists()
    fun savedApiConfig(): SavedApiConfig? = synchronized(lock) {
        if (!configExists()) {
            check(!File(root,"api-config.v1.new").exists()) { "STORAGE" }
            return null
        }
        val id = checkNotNull(boundId()) { "STORAGE" }
        check(blob.baseFile.exists() || File(root,"database-key.v1.bak").exists()) { "STORAGE" }
        val bytes = apiConfig.openRead().use { input ->
            val limit = ApiConfigCodec.SIZE+30
            val result=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(128)
            while(result.size()<limit) {
                val count=input.read(buffer,0,minOf(buffer.size,limit-result.size()))
                if(count<0) break
                check(count>0) { "STORAGE" }
                result.write(buffer,0,count)
            }
            result.toByteArray()
        }
        check(bytes.size==ApiConfigCodec.SIZE+29 && bytes[0]==1.toByte()) { "STORAGE" }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(true),GCMParameterSpec(128,bytes.copyOfRange(1,13)))
        cipher.updateAAD(configAad)
        val plain=cipher.doFinal(bytes.copyOfRange(13,bytes.size))
        try { return ApiConfigCodec.decode(plain,id) } finally { plain.fill(0); bytes.fill(0) }
    }
    /** Call only after the provider returned a verified matching GetMe identity. */
    fun saveApiConfig(config:SavedApiConfig,identity:Long):Unit = synchronized(lock) {
        check(boundId()==identity && identity>0) { "STORAGE" }
        check(blob.baseFile.exists() || File(root,"database-key.v1.bak").exists()) { "STORAGE" }
        // Never overwrite an unreadable previous configuration.
        if(configExists()) savedApiConfig()
        else check(!File(root,"api-config.v1.new").exists()) { "STORAGE" }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true)); cipher.updateAAD(configAad)
        check(cipher.iv.size==12)
        val plain=ApiConfigCodec.encode(config,identity)
        val data=try { byteArrayOf(1)+cipher.iv+cipher.doFinal(plain) } finally { plain.fill(0) }
        try {
            val stream=apiConfig.startWrite()
            try { stream.write(data); stream.fd.sync(); apiConfig.finishWrite(stream) }
            catch(e:Exception) { apiConfig.failWrite(stream); throw e }
            val actual=checkNotNull(savedApiConfig())
            check(actual.apiId==config.apiId && actual.apiHash==config.apiHash) { "STORAGE" }
        } finally { data.fill(0) }
    }
    companion object { private val lock = Any() }
}
