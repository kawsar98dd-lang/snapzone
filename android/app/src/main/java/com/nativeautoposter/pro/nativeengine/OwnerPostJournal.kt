package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.UUID

/** Private per-slot last attempt, no text, API credentials or Telegram session material.
 * Commit IN_FLIGHT before dispatch; never automatically clear uncertain attempts.
 * App-private atomic metadata, not a rollback-proof store. */
internal class OwnerPostJournal(context:Context,slot:UUID) {
    private val root=File(context.noBackupFilesDir,"owner-post-journal-v1/$slot")
    private val file=AtomicFile(File(root,"last.bin"))
    private fun readLocked():OwnerPostRecord? {
        if(!file.baseFile.exists() && !File(root,"last.bin.bak").exists()) {
            check(!File(root,"last.bin.new").exists()) { "STORAGE" }
            return null
        }
        val data=file.openRead().use { input ->
            val bytes=ByteArray(OwnerPostRules.BYTES+1)
            var count=0
            while(count<bytes.size){
                val n=input.read(bytes,count,bytes.size-count)
                if(n<0)break
                check(n>0)
                count+=n
            }
            bytes.copyOf(count)
        }
        return OwnerPostRules.decode(data)
    }
    private fun writeLocked(record:OwnerPostRecord) {
        check(root.isDirectory || root.mkdirs())
        val out=file.startWrite()
        try {out.write(OwnerPostRules.encode(record));out.fd.sync();file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
        check(readLocked()==record)
    }
    fun last(account:Long):OwnerPostRecord?=synchronized(lock){
        readLocked()?.also { check(it.accountId==account) { "STORAGE" } }
    }
    fun begin(account:Long,chat:Long,scheduledAt:Int=0):OwnerPostRecord=synchronized(lock){
        check(OwnerPostRules.canStart(last(account))) { "UNRESOLVED_POST" }
        OwnerPostRecord(UUID.randomUUID(),account,chat,OwnerPostState.IN_FLIGHT,scheduledAt=scheduledAt).also(::writeLocked)
    }
    fun finish(record:OwnerPostRecord,state:OwnerPostState,message:Long):OwnerPostRecord=synchronized(lock){
        val current=checkNotNull(last(record.accountId))
        OwnerPostRules.finish(current,record.attempt,record.accountId,record.chatId,state,message).also(::writeLocked)
    }
    companion object {private val lock=Any()}
}
