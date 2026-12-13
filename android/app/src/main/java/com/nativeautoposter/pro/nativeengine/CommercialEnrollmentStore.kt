package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate commercial enrollment; never adopts owner-pilot or legacy vaults.
 * One device identity for this install. No automatic reset, key replacement or transfer.
 * The pending marker is committed before any activation request. */
internal data class EnrollmentRecord(val device:UUID,val fingerprint:String,
                                     val pending:Boolean=false,val binding:LicenseBinding?=null) {
    init {
        require(fingerprint.matches(Regex("[0-9a-f]{64}")))
        require(binding==null || (!pending && binding.device==device && binding.fingerprint==fingerprint))
    }
}
internal object EnrollmentCodec {
    fun encode(r:EnrollmentRecord)=listOf("NAP-ENROLL-1",r.device.toString(),r.fingerprint,
        if(r.binding!=null)"BOUND" else if(r.pending)"PENDING" else "NEW",
        r.binding?.customer?.toString()?:"-",r.binding?.license?.toString()?:"-").joinToString("\n").toByteArray(Charsets.US_ASCII)
    private fun uuid(s:String)=UUID.fromString(s).also{require(it.toString()==s)}
    fun decode(bytes:ByteArray):EnrollmentRecord {
        require(bytes.size in 1..256 && bytes.all{it.toInt() in 32..126 || it==10.toByte()})
        val a=String(bytes,Charsets.US_ASCII).split('\n')
        require(a.size==6 && a[0]=="NAP-ENROLL-1")
        val device=uuid(a[1]);val fp=a[2]
        return when(a[3]){
            "NEW","PENDING"->{require(a[4]=="-" && a[5]=="-");EnrollmentRecord(device,fp,a[3]=="PENDING")}
            "BOUND"->EnrollmentRecord(device,fp,binding=LicenseBinding(uuid(a[4]),uuid(a[5]),device,fp))
            else->error("STORAGE")
        }
    }
}
internal class CommercialEnrollmentStore(context:Context, project:String?=null) {
    init { require(project==null || ProjectLicenseProtocol.validProject(project)) }
    private val root=File(context.noBackupFilesDir,if(project==null)"commercial-enrollment-v1" else "commercial-enrollment-v2/"+project)
    private val file=AtomicFile(File(root,"binding.bin"))
    private val deviceAlias=if(project==null)"nap-commercial-device-sign-v1" else "tgp2-device-sign-"+project
    private val wrapAlias=if(project==null)"nap-commercial-binding-wrap-v1" else "tgp2-binding-wrap-"+project
    private val aad=(if(project==null)"NAP/COMMERCIAL/ENROLLMENT/1" else "TGP/COMMERCIAL/ENROLLMENT/2/"+project).toByteArray(Charsets.US_ASCII)
    private fun ks()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun exists()=file.baseFile.exists()||File(root,"binding.bin.bak").exists()
    private fun secret()=(ks().getKey(wrapAlias,null) as? SecretKey)?:error("STORAGE")
    private fun spkiLocked()=checkNotNull(ks().getCertificate(deviceAlias)){"STORAGE"}.publicKey.encoded
    private fun readLocked():EnrollmentRecord {
        check(exists()){"STORAGE"}
        val bytes=file.openRead().use{input->
            val out=java.io.ByteArrayOutputStream();val buf=ByteArray(128)
            while(out.size()<286){
                val n=input.read(buf,0,minOf(buf.size,286-out.size()))
                if(n<0)break
                check(n>0);out.write(buf,0,n)
            }
            out.toByteArray()
        }
        check(bytes.size in 30..285 && bytes[0]==1.toByte()){"STORAGE"}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,secret(),GCMParameterSpec(128,bytes.copyOfRange(1,13)))
        cipher.updateAAD(aad)
        val plain=cipher.doFinal(bytes.copyOfRange(13,bytes.size))
        try {
            val r=EnrollmentCodec.decode(plain)
            check(r.fingerprint==CommercialDeviceProof.fingerprint(spkiLocked())){"STORAGE"}
            return r
        }finally{plain.fill(0);bytes.fill(0)}
    }
    private fun writeLocked(record:EnrollmentRecord) {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,secret());cipher.updateAAD(aad)
        check(cipher.iv.size==12)
        val plain=EnrollmentCodec.encode(record)
        val data=try{byteArrayOf(1)+cipher.iv+cipher.doFinal(plain)}finally{plain.fill(0)}
        try{
            val stream=file.startWrite()
            try{stream.write(data);stream.fd.sync();file.finishWrite(stream)}
            catch(e:Exception){file.failWrite(stream);throw e}
            check(readLocked()==record){"STORAGE"}
        }finally{data.fill(0)}
    }
    /** Only explicit enrollment initialization may generate keys. Orphan state is blocked. */
    fun initialize():EnrollmentRecord=synchronized(lock){
        if(exists())return@synchronized readLocked()
        val store=ks()
        check(!store.containsAlias(deviceAlias)&&!store.containsAlias(wrapAlias)&&!root.exists()){"STORAGE"}
        check(root.mkdirs()){"STORAGE"}
        val pair=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply{
            initialize(KeyGenParameterSpec.Builder(deviceAlias,KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build())
        }.generateKeyPair()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(wrapAlias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
        val record=EnrollmentRecord(UUID.randomUUID(),CommercialDeviceProof.fingerprint(pair.public.encoded))
        writeLocked(record);record
    }
    fun loadExisting():EnrollmentRecord?=synchronized(lock){
        if(exists())readLocked() else {
            val store=ks()
            check(!store.containsAlias(deviceAlias)&&!store.containsAlias(wrapAlias)&&!root.exists()){"STORAGE"}
            null
        }
    }
    fun load():EnrollmentRecord=synchronized(lock){readLocked()}
    fun markPending(expected:EnrollmentRecord):EnrollmentRecord=synchronized(lock){
        check(readLocked()==expected&&!expected.pending&&expected.binding==null){"ENROLLMENT_BLOCKED"}
        expected.copy(pending=true).also{writeLocked(it)}
    }
    fun bind(expected:EnrollmentRecord,binding:LicenseBinding):Unit=synchronized(lock){
        check(expected.pending&&readLocked()==expected&&binding.device==expected.device&&binding.fingerprint==expected.fingerprint){"STORAGE"}
        writeLocked(expected.copy(pending=false,binding=binding))
    }
    fun publicKey(expected:EnrollmentRecord):ByteArray=synchronized(lock){
        check(readLocked()==expected){"STORAGE"};spkiLocked()
    }
    fun sign(expected:EnrollmentRecord,proof:ByteArray):ByteArray=synchronized(lock){
        check(readLocked()==expected){"STORAGE"}
        val key=(ks().getKey(deviceAlias,null) as? PrivateKey)?:error("STORAGE")
        val der=Signature.getInstance("SHA256withECDSA").run{initSign(key);update(proof);sign()}
        CommercialDeviceProof.rawSignature(der)
    }
    companion object{private val lock=Any()}
}
