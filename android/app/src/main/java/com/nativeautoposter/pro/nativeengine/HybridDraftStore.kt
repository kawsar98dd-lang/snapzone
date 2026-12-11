package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One local draft per verified slot; separate from session and existing databases.
 * CAS and authenticated metadata only; no scheduler execution and no automatic key reset. */
internal class HybridDraftStore(context:Context,private val scope:AccountScope,private val accountId:Long){
    init{require(accountId>0)}
    private val root=File(context.noBackupFilesDir,"hybrid-draft-v1/"+scope.namespace())
    private val file=AtomicFile(File(root,"draft.bin"))
    private val namespace=scope.namespace()+"/"+accountId
    private val alias="nap-hybrid-draft-v1-"+MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    private val aad=("NAP/HYBRID/DRAFT/1/"+namespace).toByteArray(Charsets.UTF_8)
    private fun ks()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun exists()=file.baseFile.exists()||File(root,"draft.bin.bak").exists()
    private fun key()=(ks().getKey(alias,null) as? SecretKey)?:error("STORAGE")
    private fun readLocked():HybridDraft?{
        if(!exists()){
            check(!root.exists()&&!ks().containsAlias(alias)){"STORAGE"}
            return null
        }
        val max=HybridDraftCodec.MAX_BYTES+29
        val bytes=file.openRead().use{input->
            val data=ByteArray(max+1);var count=0
            while(count<data.size){
                val n=input.read(data,count,data.size-count)
                if(n<0)break
                check(n>0);count+=n
            }
            data.copyOf(count)
        }
        check(bytes.size in 30..max&&bytes[0]==1.toByte()){"STORAGE"}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(1,13)))
        cipher.updateAAD(aad)
        val plain=cipher.doFinal(bytes.copyOfRange(13,bytes.size))
        try{return HybridDraftCodec.decode(scope,accountId,plain)}
        finally{plain.fill(0);bytes.fill(0)}
    }
    fun load():HybridDraft?=synchronized(lock){readLocked()}
    fun replace(expected:HybridDraft?,next:HybridDraft):Unit=synchronized(lock){
        check(readLocked()==expected){"STALE_DRAFT"}
        require(next.plan.scope==scope&&next.plan.accountId==accountId&&!next.plan.enabled)
        if(expected==null)require(next.state==HybridDraftState.DRAFT&&next.plan.revision==1L)
        else if(expected.state==HybridDraftState.CANCELLED){
            require(next==HybridDraftRules.startNew(expected,expected.plan.revision,next.plan))
        }else{
            val old=expected.plan;val p=next.plan
            require(p.id==old.id&&p.chatId==old.chatId&&p.revision==Math.addExact(old.revision,1L))
            if(next.state!=expected.state)require(next==HybridDraftRules.transition(expected,old.revision,next.state))
            else require(next==HybridDraftRules.edit(expected,old.revision,p))
        }
        val secret=if(exists())key()else{
            check(root.mkdirs()){"STORAGE"}
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
                init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
            }.generateKey()
        }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,secret);cipher.updateAAD(aad);check(cipher.iv.size==12)
        val plain=HybridDraftCodec.encode(next)
        val data=try{byteArrayOf(1)+cipher.iv+cipher.doFinal(plain)}finally{plain.fill(0)}
        try{
            val stream=file.startWrite()
            try{stream.write(data);stream.fd.sync();file.finishWrite(stream)}
            catch(e:Exception){file.failWrite(stream);throw e}
            check(readLocked()==next){"STORAGE"}
        }finally{data.fill(0)}
    }
    companion object{private val lock=Any()}
}
