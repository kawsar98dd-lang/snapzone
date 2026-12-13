package com.nativeautoposter.pro.nativeengine
fun main(){
 val o=ProjectNativeOwnership();check(o.idle());println("PASS initial idle")
 val a=checkNotNull(o.acquire());check(o.active(a)&&o.acquire()==null);println("PASS exclusive acquisition")
 o.stop(a);check(!o.active(a));println("PASS closing invalidates admission")
 check(!o.release(a,false,false)&&o.acquire()==null);println("PASS ambiguous close quarantine")
 check(o.release(a,true,false));println("PASS confirmed closure")
 val b=checkNotNull(o.acquire());check(!o.release(a,true,false)&&o.active(b));println("PASS stale closure cannot release new owner")
 o.stop(b);check(o.release(b,false,true)&&o.idle());println("PASS precreation failure release")
 repeat(10000){ val t=checkNotNull(o.acquire());o.stop(t);check(o.acquire()==null);check(o.release(t,true,false)) };check(o.idle());println("PASS 10000 sequential transitions")
}
