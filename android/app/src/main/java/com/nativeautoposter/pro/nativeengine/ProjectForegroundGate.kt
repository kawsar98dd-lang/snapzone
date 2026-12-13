package com.nativeautoposter.pro.nativeengine

import java.util.concurrent.atomic.AtomicLong

/** Nonblocking lifecycle fence: late responses from a previous foreground
 * interval cannot authorize a session in a new foreground interval. */
internal class ProjectForegroundGate {
    private val epoch=AtomicLong(0L)
    fun setForeground(value:Boolean){
        while(true){
            val old=epoch.get()
            if((old and 1L==1L)==value)return
            if(epoch.compareAndSet(old,old+1L))return
        }
    }
    fun capture():Long?=epoch.get().takeIf{it and 1L==1L}
    fun valid(token:Long):Boolean=token and 1L==1L&&epoch.get()==token
}
