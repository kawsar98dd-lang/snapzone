package com.nativeautoposter.pro.nativeengine

/** Process-local evidence only; ordinary disconnect never qualifies. */
internal class ProjectLogoutEvidence {
    private var requested=false
    private var acknowledged=false
    private var loggingOut=false
    private var closed=false
    private var invalid=false
    fun request(){check(!requested&&!closed);requested=true}
    fun acknowledge(ok:Boolean){if(!requested||!ok)invalid=true else acknowledged=true}
    fun loggingOut(){if(requested)loggingOut=true}
    fun closed(){closed=true}
    fun invalidate(){invalid=true}
    fun confirmed()=requested&&acknowledged&&loggingOut&&closed&&!invalid
}
