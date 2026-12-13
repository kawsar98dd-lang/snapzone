package com.nativeautoposter.pro.nativeengine

/** Main-thread confined. A pending or ambiguous native client retains ownership.
 * Neither timeout nor backgrounding proves provider closure. */
internal class ProjectNativeOwnership {
    private var next=0L
    private var owner:Long?=null
    private var closing=false
    fun idle()=owner==null
    fun acquire():Long? {
        if(owner!=null)return null
        next=Math.addExact(next,1L);owner=next;closing=false;return next
    }
    fun active(token:Long)=owner==token&&!closing
    fun stop(token:Long){if(owner==token)closing=true}
    fun release(token:Long,providerClosed:Boolean,neverCreated:Boolean):Boolean {
        if(owner!=token||(!providerClosed&&!neverCreated))return false
        owner=null;closing=false;return true
    }
}
