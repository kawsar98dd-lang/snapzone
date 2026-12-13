package com.nativeautoposter.pro.nativeengine

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID

internal data class ProjectBinding(val project:String,val customer:UUID,val license:UUID,val device:UUID,val fingerprint:String){
    init{require(ProjectLicenseProtocol.validProject(project)&&fingerprint.matches(Regex("[0-9a-f]{64}")))}
}
internal object ProjectLicenseProtocol {
    fun validProject(s:String)=s.matches(Regex("[a-z0-9_-]{1,64}"))
    fun b64(b:ByteArray)=Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun decode(s:String,max:Int):ByteArray {
        require(s.length<=(max*4+2)/3&&s.matches(Regex("[A-Za-z0-9_-]+")))
        return Base64.getUrlDecoder().decode(s).also{require(it.size<=max&&b64(it)==s)}
    }
    fun validCode(code:String)=runCatching{code.startsWith("TGP-A2.")&&decode(code.substring(7),32).size==32}.getOrDefault(false)
    fun hex(b:ByteArray)=b.joinToString(""){"%02x".format(it.toInt() and 255)}
    fun proof(purpose:String,project:String,device:UUID,fingerprint:String,nonce:ByteArray,timestamp:Long,code:String?=null,slot:String?=null,identity:Long?=null):ByteArray {
        require(validProject(project)&&fingerprint.matches(Regex("[0-9a-f]{64}"))&&nonce.size==32&&timestamp>0)
        require(identity==null||purpose in setOf("identity-bind","identity-check"))
        val tail=when(purpose){
            "identity-bind","identity-check"->{require(code==null&&slot!=null&&UUID.fromString(slot).toString()==slot&&identity!=null&&identity>0);slot+"\n"+identity}
            "activate"->{require(code!=null&&validCode(code)&&slot==null);hex(MessageDigest.getInstance("SHA-256").digest(code.toByteArray(Charsets.US_ASCII)))}
            "renew","recover"->{require(code==null&&slot==null);""}
            "slot-list"->{require(code==null&&slot=="-");"-"}
            "slot-allocate","slot-check","slot-release-request"->{require(code==null&&slot!=null&&UUID.fromString(slot).toString()==slot);slot}
            else->error("PURPOSE")
        }
        return listOf("TGP2-DEVICE-"+purpose.uppercase(java.util.Locale.ROOT),"tgpostone-license","tgpostone-android",project,device.toString(),fingerprint,b64(nonce),timestamp.toString(),tail).joinToString("\n").toByteArray(Charsets.US_ASCII)
    }
}
internal data class ProjectLease(val binding:ProjectBinding,val sequence:Long,val revision:Long,val limit:Int,val featureMask:Int,val expiresAt:Long,private val anchor:Long,private val received:Long){
    fun validAt(elapsed:Long):Boolean {
        if(elapsed<received||received<0)return false
        val delta=elapsed-received
        return delta<=300_000L&&anchor+(delta+999L)/1000L<expiresAt
    }
}
internal class ProjectLeaseVerifier(trustedSpki:Map<String,ByteArray>){
    private val kidPattern=Regex("[A-Za-z0-9_-]{1,32}")
    private val keys=trustedSpki.mapValues{(kid,spki)->
        require(kidPattern.matches(kid)&&spki.size in 64..256)
        val key=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as ECPublicKey
        val params=AlgorithmParameters.getInstance("EC").apply{init(ECGenParameterSpec("secp256r1"))}.getParameterSpec(ECParameterSpec::class.java)
        require(key.params.curve==params.curve&&key.params.generator==params.generator&&key.params.order==params.order&&key.params.cofactor==params.cofactor);key
    }
    private val order=BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551",16)
    private fun der(raw:ByteArray):ByteArray {
        require(raw.size==64)
        fun integer(b:ByteArray):ByteArray{val n=BigInteger(1,b);require(n.signum()>0&&n<order);val v=n.toByteArray();return byteArrayOf(2,v.size.toByte())+v}
        val v=integer(raw.copyOfRange(0,32))+integer(raw.copyOfRange(32,64));return byteArrayOf(48,v.size.toByte())+v
    }
    private fun number(s:String):Long{require(s.matches(Regex("0|[1-9][0-9]{0,15}")));return s.toLong().also{require(it<=9_007_199_254_740_991L)}}
    fun verify(token:String,binding:ProjectBinding,nonce:ByteArray,sent:Long,received:Long):ProjectLease?=try{
        require(token.length<=2048&&nonce.size==32&&sent>=0&&received>=sent&&received-sent<=30_000L)
        val t=token.split('.');require(t.size==4&&t[0]=="TGP2"&&kidPattern.matches(t[1]))
        val key=checkNotNull(keys[t[1]]);val p=ProjectLicenseProtocol.decode(t[2],1024)
        require(Signature.getInstance("SHA256withECDSA").run{initVerify(key);update(p);verify(der(ProjectLicenseProtocol.decode(t[3],64)))})
        require(p.all{it.toInt() in 32..126||it==10.toByte()})
        val a=String(p,Charsets.US_ASCII).split('\n')
        require(a.size==16&&a[0]=="TGP2"&&a[1]=="tgpostone-license"&&a[2]=="tgpostone-android"&&a[3]==t[1]&&a[4]==binding.project&&a[5]==binding.customer.toString()&&a[6]==binding.license.toString()&&a[7]==binding.device.toString()&&a[8]==binding.fingerprint)
        require(MessageDigest.isEqual(ProjectLicenseProtocol.decode(a[9],32),nonce))
        val seq=number(a[10]);val rev=number(a[11]);val limit=number(a[12]);val mask=number(a[13]);val issued=number(a[14]);val expires=number(a[15])
        require(seq>0&&rev>0&&limit in setOf(5L,10L,15L,20L,30L)&&mask in 0..31L&&issued>0&&expires>issued&&expires-issued<=300L)
        val anchor=issued+(received-sent+999L)/1000L;require(anchor<expires)
        ProjectLease(binding,seq,rev,limit.toInt(),mask.toInt(),expires,anchor,received)
    }catch(_:Exception){null}
}
