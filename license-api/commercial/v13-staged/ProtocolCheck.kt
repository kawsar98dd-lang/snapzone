package com.nativeautoposter.pro.nativeengine
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
fun main(){
 val kp=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
 val binding=ProjectBinding("one",UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64));val n=ByteArray(32){it.toByte()}
 val v=ProjectLeaseVerifier(mapOf("k1" to kp.public.encoded));val b64=ProjectLicenseProtocol::b64
 fun token(project:String="one",limit:String="5",expiry:String="1300",aud:String="tgpostone-android"):String{
  val p=listOf("TGP2","tgpostone-license",aud,"k1",project,binding.customer.toString(),binding.license.toString(),binding.device.toString(),binding.fingerprint,b64(n),"1","1",limit,"31","1000",expiry).joinToString("\n").toByteArray()
  val s=Signature.getInstance("SHA256withECDSAinP1363Format").run{initSign(kp.private);update(p);sign()};return "TGP2.k1.${b64(p)}.${b64(s)}"
 }
 val good=token(); val lease=checkNotNull(v.verify(good,binding,n,10,20));check(lease.limit==5&&lease.validAt(20));println("PASS valid signature")
 check(v.verify(token(project="two"),binding,n,10,20)==null);println("PASS project isolation")
 check(v.verify(good,binding,ByteArray(32),10,20)==null);println("PASS nonce binding")
 check(v.verify(good,binding,n,10,30011)==null);println("PASS RTT limit")
 check(v.verify(token(expiry="1301"),binding,n,10,20)==null);println("PASS lease duration")
 check(v.verify(token(limit="99"),binding,n,10,20)==null);println("PASS package limit")
 check(v.verify(token(aud="other"),binding,n,10,20)==null);println("PASS audience")
 check(v.verify(good,binding.copy(device=UUID.randomUUID()),n,10,20)==null);println("PASS device binding")
 check(!lease.validAt(300020));println("PASS monotonic expiry")
 val parts=good.split('.').toMutableList();val sig=ProjectLicenseProtocol.decode(parts[3],64);sig[0]=(sig[0].toInt() xor 1).toByte();parts[3]=b64(sig);check(v.verify(parts.joinToString("."),binding,n,10,20)==null);println("PASS signature tamper")
 val code="TGP-A2."+b64(n);check(ProjectLicenseProtocol.validCode(code)&&!ProjectLicenseProtocol.validCode("NAP-A1."+b64(n)));println("PASS code format")
 val slot=UUID.randomUUID().toString();val proof=ProjectLicenseProtocol.proof("slot-check","one",binding.device,binding.fingerprint,n,1000,slot=slot);check(String(proof).endsWith("\n$slot")&&String(proof).startsWith("TGP2-DEVICE-SLOT-CHECK\n"));println("PASS signed slot contract")
}
