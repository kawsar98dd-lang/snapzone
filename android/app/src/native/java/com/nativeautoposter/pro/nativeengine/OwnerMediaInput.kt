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
internal data class OwnerMediaInput(val uri:Uri,val kind:OwnerMediaKind)
internal object OwnerMediaStage {
    /** Only used when no SendMessage invocation has begun for this attempt. */
    fun cleanupUnsent(context:Context,slot:UUID,attempt:UUID) {
        val root=File(context.noBackupFilesDir,"owner-post-media-v1/$slot")
        for(suffix in listOf(".image",".mp4")) File(root,attempt.toString()+suffix).delete()
    }
    fun prepare(context:Context,slot:UUID,attempt:UUID,source:OwnerMediaInput,caption:String,checkActive:()->Unit={}):Pair<File,TdApi.InputMessageContent> {
        return prepareIn(context,File(context.noBackupFilesDir,"owner-post-media-v1/$slot"),attempt,source,caption,checkActive)
    }
    /** Caller supplies a private project-scoped directory, never a URI-derived path. */
    fun prepareIn(context:Context,root:File,attempt:UUID,source:OwnerMediaInput,caption:String,checkActive:()->Unit={}):Pair<File,TdApi.InputMessageContent> {
        checkActive()
        require(source.uri.scheme=="content" && caption.length<=OwnerMediaRules.CAPTION_MAX && !caption.contains('\u0000'))
        check(root.isDirectory || root.mkdirs())
        val limit=OwnerMediaRules.maxBytes(source.kind)
        val file=File(root,attempt.toString()+if(source.kind==OwnerMediaKind.PHOTO)".image" else ".mp4")
        check(file.createNewFile())
        try {
            val mime=context.contentResolver.getType(source.uri)
            require(OwnerMediaRules.acceptsMime(source.kind,mime))
            checkActive()
            checkNotNull(context.contentResolver.openInputStream(source.uri)).use { input ->
                file.outputStream().use { output ->
                    val buffer=ByteArray(64*1024);var total=0L
                    while(true){
                        checkActive()
                        val count=input.read(buffer)
                        checkActive()
                        if(count<0)break
                        check(count>0)
                        total+=count;require(total<=limit)
                        output.write(buffer,0,count)
                    }
                    require(OwnerMediaRules.validSize(source.kind,total));checkActive();output.fd.sync()
                }
            }
            checkActive()
            val text=TdApi.FormattedText(caption,emptyArray<TdApi.TextEntity>())
            val local=TdApi.InputFileLocal(file.absolutePath)
            val content=if(source.kind==OwnerMediaKind.PHOTO){
                val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeFile(file.absolutePath,options)
                val w=options.outWidth;val h=options.outHeight
                require(OwnerMediaRules.acceptsMime(source.kind,options.outMimeType)&&OwnerMediaRules.validPhoto(w,h))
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
                    require(OwnerMediaRules.validVideo(w,h,micros))
                    TdApi.InputMessageVideo(TdApi.InputVideo(local,null,null,0,intArrayOf(),
                        ((micros+999999)/1000000).toInt(),w,h,false),text,false,null,false)
                } finally {extractor.release()}
            }
            checkActive()
            return file to content
        } catch(e:Exception){file.delete();throw e}
    }
}
