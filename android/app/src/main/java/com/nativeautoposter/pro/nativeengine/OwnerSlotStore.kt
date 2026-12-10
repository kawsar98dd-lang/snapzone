package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.UUID

internal class DuplicatePilotIdentity:IllegalStateException("DUPLICATE_IDENTITY")

/** Only opaque slot UUIDs in this private no-backup catalog. Identities and API config
 * remain in their separate vaults. No delete/reset or automatic adoption of orphan slots.
 * Process-local synchronization; actual pilot application has one process/client.
 */
internal class OwnerSlotStore(context:Context) {
    private val app=context.applicationContext
    private val root=File(app.noBackupFilesDir,"owner-slots-v1")
    private val file=AtomicFile(File(root,"catalog.bin"))
    private val scopedRoot=File(app.noBackupFilesDir,OwnerSlotRules.scopedRoot)
    private fun exists()=file.baseFile.exists() || File(root,"catalog.bin.bak").exists()
    private fun readLocked():List<UUID> {
        if(!exists()) {
            check(!scopedRoot.exists() && !File(root,"catalog.bin.new").exists()) { "STORAGE" }
            return listOf(OwnerSlotRules.LEGACY)
        }
        val bytes=file.openRead().use { input ->
            val result=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(128)
            val max=OwnerSlotRules.MAX_BYTES+1
            while(result.size()<max) {
                val count=input.read(buffer,0,minOf(buffer.size,max-result.size()))
                if(count<0)break
                check(count>0)
                result.write(buffer,0,count)
            }
            result.toByteArray()
        }
        val ids=OwnerSlotRules.decode(bytes)
        if(scopedRoot.exists()) {
            val children=checkNotNull(scopedRoot.listFiles()) { "STORAGE" }
            check(children.all { it.isDirectory && ids.drop(1).any { id->id.toString()==it.name } }) { "STORAGE" }
        }
        return ids
    }
    private fun writeLocked(ids:List<UUID>) {
        val bytes=OwnerSlotRules.encode(ids)
        check(root.isDirectory || root.mkdirs()) { "STORAGE" }
        val out=file.startWrite()
        try {out.write(bytes);out.fd.sync();file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
        check(readLocked()==ids) { "STORAGE" }
    }
    fun list():List<UUID> = synchronized(lock){readLocked()}
    // Bound means previously verified, not currently logged in or connected.
    fun boundSlots():Set<UUID> = synchronized(lock){
        readLocked().filter { NativeVault(app,OwnerSlotRules.scope(it)).boundId()!=null }.toSet()
    }
    /** Only the owner pilot, on explicit connection restore. Does not copy session data. */
    fun apiConfigForSlot(id:UUID):ApiConfigChoice?=synchronized(lock) {
        check(id in readLocked()) { "STORAGE" }
        val selected=NativeVault(app,OwnerSlotRules.scope(id))
        ApiConfigReuse.choose(
            local={selected.savedApiConfig()},
            isNewSlot={id!=OwnerSlotRules.LEGACY && selected.boundId()==null},
            first={NativeVault(app).savedApiConfig()}
        )
    }
    fun requireSlot(id:UUID) = synchronized(lock){check(id in readLocked()) { "STORAGE" }}
    fun add():List<UUID> = synchronized(lock) {
        val ids=readLocked()
        // First preserve and verify the legacy identity before adding another login.
        check(NativeVault(app).boundId()!=null) { "FIRST_ACCOUNT_REQUIRED" }
        val next=OwnerSlotRules.append(ids,UUID.randomUUID())
        writeLocked(next)
        next
    }
    /** Only called after actual GetMe. Check all known identities before binding selected slot. */
    fun verifyAndBind(slot:UUID,id:Long):Long? = synchronized(lock) {
        val ids=readLocked()
        check(slot in ids)
        val bindings=ids.associateWith { NativeVault(app,OwnerSlotRules.scope(it)).boundId() }
        if(!OwnerSlotRules.identityAvailable(slot,id,bindings)) throw DuplicatePilotIdentity()
        val previous=bindings[slot]
        NativeVault(app,OwnerSlotRules.scope(slot)).bind(id)
        previous
    }
    companion object {private val lock=Any()}
}
