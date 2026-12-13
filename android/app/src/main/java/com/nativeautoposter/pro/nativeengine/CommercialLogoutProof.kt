package com.nativeautoposter.pro.nativeengine

/** Process-local evidence. A Close response, timeout, or restart is not logout proof.
 * Only the session adapter feeds actual authorization states. No credentials retained. */
internal data class CommercialLogoutProof(val scope:AccountScope,val accountId:Long){
    init{require(accountId>0)}
}
internal class CommercialLogoutTracker(private val scope:AccountScope){
    private var requested:Long?=null
    private var loggingOut=false
    private var closed=false
    fun request(accountId:Long){
        require(accountId>0)
        requested=accountId;loggingOut=false;closed=false
    }
    fun providerLoggingOut(){if(requested!=null&&!closed)loggingOut=true}
    fun providerClosed(){closed=true}
    /** A missed close deadline or transport failure permanently revokes this attempt.
     * A subsequent Closed may release the client, but cannot restore logout proof. */
    fun invalidate(){requested=null;loggingOut=false;closed=false}
    fun proof():CommercialLogoutProof?=requested?.takeIf{loggingOut&&closed}?.let{CommercialLogoutProof(scope,it)}
}
