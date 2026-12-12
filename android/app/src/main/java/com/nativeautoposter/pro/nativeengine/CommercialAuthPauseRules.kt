package com.nativeautoposter.pro.nativeengine

/** A short, passive pause to read OTP, retrieve 2FA or explicitly pick a file. No credentials,
 * provider requests, background login, wake lock or retry are allowed during pause.
 * ElapsedRealtime protects resume after sleep; a Handler timer is only best effort. */
internal object CommercialAuthPauseRules {
    const val MAX_PAUSE_MS=90_000L
    fun deadline(stage:AuthStage,busy:Boolean,ioInFlight:Int,now:Long,leaseRemaining:Long,explicitPicker:Boolean=false):Long? {
        val passiveStage=stage in setOf(AuthStage.CODE,AuthStage.PASSWORD)||(stage==AuthStage.READY&&explicitPicker)
        if(!passiveStage||busy||ioInFlight!=0||
            now<0||leaseRemaining<=0)return null
        val duration=minOf(MAX_PAUSE_MS,leaseRemaining)
        if(now>Long.MAX_VALUE-duration)return null
        return now+duration
    }
    fun canResume(deadline:Long?,now:Long,leaseAllowed:Boolean):Boolean =
        leaseAllowed&&deadline!=null&&now>=0&&now<deadline
}
