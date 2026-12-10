package com.nativeautoposter.pro.nativeengine

import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** Exact NAP1 proof encoding, independent of Android/transport. */
internal object CommercialDeviceProof {
    private val order=BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551",16)
    fun b64(bytes:ByteArray)=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    fun fingerprint(spki:ByteArray):String {
        require(spki.size in 64..256)
        return hex(MessageDigest.getInstance("SHA-256").digest(spki))
    }
    fun validCode(code:String):Boolean=runCatching {
        require(code.startsWith("NAP-A1.") && code.length==50)
        val text=code.substring(7)
        val bytes=Base64.getUrlDecoder().decode(text)
        bytes.size==32 && b64(bytes)==text
    }.getOrDefault(false)
    private fun fields(vararg values:String)=values.joinToString("\n").toByteArray(Charsets.US_ASCII)
    fun activation(code:String,device:UUID,fingerprint:String,nonce:ByteArray,timestamp:Long):ByteArray {
        require(validCode(code) && fingerprint.matches(Regex("[0-9a-f]{64}")) && nonce.size==32 && timestamp>0)
        val hash=hex(MessageDigest.getInstance("SHA-256").digest(code.toByteArray(Charsets.US_ASCII)))
        return fields("NAP1-DEVICE-ACTIVATE","native-autoposter-license",device.toString(),fingerprint,hash,b64(nonce),timestamp.toString())
    }
    fun recovery(device:UUID,fingerprint:String,nonce:ByteArray,timestamp:Long):ByteArray {
        require(fingerprint.matches(Regex("[0-9a-f]{64}"))&&nonce.size==32&&timestamp>0)
        return fields("NAP1-DEVICE-RECOVER","native-autoposter-license",device.toString(),fingerprint,b64(nonce),timestamp.toString())
    }
    fun renewal(binding:LicenseBinding,nonce:ByteArray,timestamp:Long):ByteArray {
        require(nonce.size==32 && timestamp>0)
        return fields("NAP1-DEVICE-RENEW","native-autoposter-license",binding.customer.toString(),
            binding.license.toString(),binding.device.toString(),binding.fingerprint,b64(nonce),timestamp.toString())
    }
    /** Strict DER ECDSA P-256 -> raw r||s, no negative or noncanonical integers. */
    fun rawSignature(der:ByteArray):ByteArray {
        require(der.size in 8..72)
        var pos=0
        fun read()=der[pos++].toInt() and 255
        require(read()==48 && read()==der.size-2)
        fun integer():ByteArray {
            require(read()==2)
            val len=read()
            require(len in 1..33 && pos+len<=der.size)
            val bytes=der.copyOfRange(pos,pos+len);pos+=len
            require(bytes[0].toInt()>=0)
            require(len==1 || bytes[0]!=0.toByte() || bytes[1].toInt()<0)
            val n=BigInteger(bytes)
            require(n.signum()>0 && n<order)
            val magnitude=if(bytes[0]==0.toByte())bytes.copyOfRange(1,len)else bytes
            require(magnitude.size<=32)
            return ByteArray(32-magnitude.size)+magnitude
        }
        val result=integer()+integer()
        require(pos==der.size)
        return result
    }
}
