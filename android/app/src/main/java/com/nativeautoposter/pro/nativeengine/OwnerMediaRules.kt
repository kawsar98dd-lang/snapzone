package com.nativeautoposter.pro.nativeengine

/** Local candidate limits, not Telegram service limits. Never uploads or reads files. */
internal enum class OwnerMediaKind { PHOTO, VIDEO }
internal object OwnerMediaRules {
    const val PHOTO_BYTES=10L*1024*1024
    const val VIDEO_BYTES=50L*1024*1024
    const val CAPTION_MAX=1024
    fun maxBytes(kind:OwnerMediaKind)=if(kind==OwnerMediaKind.PHOTO)PHOTO_BYTES else VIDEO_BYTES
    fun acceptsMime(kind:OwnerMediaKind,mime:String?)=when(kind){
        OwnerMediaKind.PHOTO->mime=="image/jpeg"||mime=="image/png"
        OwnerMediaKind.VIDEO->mime=="video/mp4"
    }
    fun validSize(kind:OwnerMediaKind,bytes:Long)=bytes in 1..maxBytes(kind)
    fun validPhoto(w:Int,h:Int)=w in 1..9999&&h in 1..9999&&w+h<=10000&&maxOf(w,h)<=20L*minOf(w,h)
    fun validVideo(w:Int,h:Int,micros:Long)=w in 1..4096&&h in 1..4096&&micros in 1..600_000_000L
}
