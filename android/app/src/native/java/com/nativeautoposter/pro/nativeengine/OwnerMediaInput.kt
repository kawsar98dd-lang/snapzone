package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.util.UUID
import org.drinkless.tdlib.TdApi

/** Local, user-selected content only. No broad storage permissions or remote URLs.
 * Private staging is intentionally retained if delivery is uncertain.
 */
internal enum class OwnerMediaKind { PHOTO, VIDEO }
internal data class OwnerMediaInput(val uri:Uri,val kind:OwnerMediaKind)
internal object OwnerMediaStage {
    /** Only used when no SendMessage invocation has begun for this attempt. */
    fun cleanupUnsent(context:Context,slot:UUID,attempt:UUID) {
        val root=File(context.noBackupFilesDir,"owner-post-media-v1/$slot")
        for(suffix in listOf(".image",".mp4")) File(root,attempt.toString()+suffix).delete()
    }
    fun prepare(context:Context,slot:UUID,attempt:UUID,source:OwnerMediaInput,caption:String):Pair<File,TdApi.InputMessageContent> {
        require(source.uri.scheme=="content" && caption.length<=1024 && !caption.contains('\u0000'))
        val root=File(context.noBackupFilesDir,"owner-post-media-v1/$slot")
        check(root.isDirectory || root.mkdirs())
        val limit=if(source.kind==OwnerMediaKind.PHOTO)10L*1024*1024 else 50L*1024*1024
        val file=File(root,attempt.toString()+if(source.kind==OwnerMediaKind.PHOTO)".image" else ".mp4")
        check(file.createNewFile())
        try {
            val mime=context.contentResolver.getType(source.uri)
            require(if(source.kind==OwnerMediaKind.PHOTO)mime in setOf("image/jpeg","image/png") else mime=="video/mp4")
            checkNotNull(context.contentResolver.openInputStream(source.uri)).use { input ->
                file.outputStream().use { output ->
                    val buffer=ByteArray(64*1024);var total=0L
                    while(true){
                        val count=input.read(buffer)
                        if(count<0)break
                        check(count>0)
                        total+=count;require(total<=limit)
                        output.write(buffer,0,count)
                    }
                    require(total>0);output.fd.sync()
                }
            }
            val text=TdApi.FormattedText(caption,emptyArray<TdApi.TextEntity>())
            val local=TdApi.InputFileLocal(file.absolutePath)
            val content=if(source.kind==OwnerMediaKind.PHOTO){
                val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeFile(file.absolutePath,options)
                val w=options.outWidth;val h=options.outHeight
                require(options.outMimeType in setOf("image/jpeg","image/png") && w in 1..9999 && h in 1..9999 &&
                    w+h<=10000 && maxOf(w,h)<=20L*minOf(w,h))
                TdApi.InputMessagePhoto(TdApi.InputPhoto(local,null,null,intArrayOf(),w,h),text,false,null,false)
            } else {
                val extractor=MediaExtractor()
                try {
                    extractor.setDataSource(file.absolutePath)
                    val tracks=(0 until extractor.trackCount).map{extractor.getTrackFormat(it)}
                    val video=tracks.single{it.getString(MediaFormat.KEY_MIME)=="video/avc"}
                    require(tracks.count{it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}==1)
                    val w=video.getInteger(MediaFormat.KEY_WIDTH);val h=video.getInteger(MediaFormat.KEY_HEIGHT)
                    val micros=video.getLong(MediaFormat.KEY_DURATION)
                    require(w in 1..4096 && h in 1..4096 && micros in 1..600_000_000L)
                    TdApi.InputMessageVideo(TdApi.InputVideo(local,null,null,0,intArrayOf(),
                        ((micros+999999)/1000000).toInt(),w,h,false),text,false,null,false)
                } finally {extractor.release()}
            }
            return file to content
        } catch(e:Exception){file.delete();throw e}
    }
}
