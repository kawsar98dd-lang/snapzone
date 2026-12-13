package com.nativeautoposter.pro.nativeengine
import org.junit.Assert.*
import org.junit.Test
class ProjectNativeOwnershipTest {
 @Test fun exclusiveAndQuarantined(){
  val o=ProjectNativeOwnership();val a=checkNotNull(o.acquire())
  assertTrue(o.active(a));assertNull(o.acquire());o.stop(a)
  assertFalse(o.active(a));assertFalse(o.release(a,false,false));assertNull(o.acquire())
  assertTrue(o.release(a,true,false));val b=checkNotNull(o.acquire())
  assertFalse(o.release(a,true,false));assertTrue(o.active(b))
 }
 @Test fun preCreationFailureCanRelease(){
  val o=ProjectNativeOwnership();val a=checkNotNull(o.acquire());o.stop(a)
  assertTrue(o.release(a,false,true));assertTrue(o.idle())
 }
}
