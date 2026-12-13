package com.nativeautoposter.pro.nativeengine
import java.util.UUID
fun main(){
 val slot="11111111-1111-1111-1111-111111111111";val device=UUID.fromString("22222222-2222-2222-2222-222222222222");val n=ByteArray(32);val fp="a".repeat(64)
 fun proof(p:String="identity-bind",i:Long?=123L,s:String=slot,project:String="one")=ProjectLicenseProtocol.proof(p,project,device,fp,n,1000,slot=s,identity=i)
 val expected=listOf("TGP2-DEVICE-IDENTITY-BIND","tgpostone-license","tgpostone-android","one",device.toString(),fp,ProjectLicenseProtocol.b64(n),"1000",slot,"123").joinToString("\n")
 check(String(proof())==expected);println("PASS canonical identity bytes")
 check(!proof().contentEquals(proof("identity-check")));println("PASS action separation")
 check(!proof().contentEquals(proof(i=124)));println("PASS identity separation")
 check(!proof().contentEquals(proof(project="two")));println("PASS project separation")
 check(runCatching{proof(i=0)}.isFailure);println("PASS reject zero")
 check(runCatching{proof(i=null)}.isFailure);println("PASS reject missing")
 check(runCatching{proof(s="not-uuid")}.isFailure);println("PASS reject bad slot")
 check(runCatching{proof("slot-check")}.isFailure);println("PASS reject identity on old purpose")
}
