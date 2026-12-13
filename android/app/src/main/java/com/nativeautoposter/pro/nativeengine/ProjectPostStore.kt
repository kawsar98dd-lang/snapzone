package com.nativeautoposter.pro.nativeengine

import android.util.AtomicFile
import java.io.File
import java.util.UUID

/** Same project/customer/license/slot vault root, no legacy journal changes.
 * Stores no message text, media, OTP, or secrets. Atomic fail-closed metadata. */
internal class ProjectPostStore(root:File,private val account:Long){
    private val media=File(root,"project-post-stage-v1")
    private val file=AtomicFile(File(root,"project-post-ledger.v1"))
    private fun read():List<ProjectPostEntry>{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists()){
            check(!File(file.baseFile.path+".new").exists());return emptyList()
        }
        val max=8+ProjectPostLedger.LIMIT*ProjectPostLedger.ENTRY_BYTES
        val raw=file.openRead().use{input->val b=ByteArray(max+1);var n=0;while(n<b.size){val k=input.read(b,n,b.size-n);if(k<0)break;check(k>0);n+=k};b.copyOf(n)}
        return ProjectPostLedger.decode(raw,account)
    }
    private fun write(entries:List<ProjectPostEntry>){
        val b=ProjectPostLedger.encode(entries,account);val out=file.startWrite()
        try{out.write(b);out.fd.sync();file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
        check(read()==entries)
    }
    /** Cleanup before retention. Any still-present canonical media file pins its receipt.
     * Unknown/uncertain media is never silently removed; failed deletion also pins metadata. */
    private fun maintain(now:Long):Pair<List<ProjectPostEntry>,Set<UUID>> {
        val old=read()
        val path=media.toPath()
        val noFollow=java.nio.file.LinkOption.NOFOLLOW_LINKS
        val pinned=if(java.nio.file.Files.notExists(path,noFollow))emptySet() else {
            check(java.nio.file.Files.isDirectory(path,noFollow))
            val files=checkNotNull(media.listFiles())
            for(f in files){
                if(java.nio.file.Files.isRegularFile(f.toPath(),noFollow)&&ProjectMediaRules.mayClean(f.name,old))f.delete()
            }
            ProjectMediaRules.pinnedAttempts(checkNotNull(media.list()).toList())
        }
        val next=ProjectPostLedger.retain(old,account,now,pinned)
        if(old!=next)write(next)
        return next to pinned
    }
    /** After observed provider closure and drained IO; no unknown files or links. */
    fun discardReviewedMedia(providerClosed:Boolean,confirmed:Boolean):Boolean=synchronized(lock){
        if(!providerClosed||!confirmed)return@synchronized false
        val noFollow=java.nio.file.LinkOption.NOFOLLOW_LINKS
        if(!java.nio.file.Files.isDirectory(media.toPath(),noFollow))return@synchronized false
        val f=media.listFiles()?.singleOrNull()?:return@synchronized false
        if(!java.nio.file.Files.isRegularFile(f.toPath(),noFollow)||!ProjectMediaRules.mayDiscardReviewed(f.name,read(),account,providerClosed,confirmed))return@synchronized false
        // Keep the ledger untouched; this is not a delivery receipt.
        java.nio.file.Files.deleteIfExists(f.toPath())&&java.nio.file.Files.notExists(f.toPath(),noFollow)
    }
    fun history(now:Long):List<ProjectPostEntry> = synchronized(lock){maintain(now).first}
    fun begin(chat:Long,at:Int,now:Long):OwnerPostRecord=synchronized(lock){val (old,pinned)=maintain(now);val next=ProjectPostLedger.begin(old,account,chat,at,now,UUID.randomUUID(),pinned);write(next);next.first().record}
    fun finish(id:UUID,state:OwnerPostState,message:Long,now:Long)=synchronized(lock){write(ProjectPostLedger.finish(read(),account,id,state,message,now))}
    fun review(id:UUID,confirmed:Boolean,now:Long)=synchronized(lock){write(ProjectPostLedger.review(read(),account,id,confirmed,now))}
    fun changeSchedule(chat:Long,row:OwnerScheduledRow,newAt:Int?,now:Long,outcome:ScheduleControlOutcome)=synchronized(lock){write(ProjectPostLedger.changeSchedule(read(),account,chat,row,newAt,now,outcome))}
    companion object{private val lock=Any()}
}
