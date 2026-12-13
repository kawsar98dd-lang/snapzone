package com.nativeautoposter.pro.nativeengine

import java.util.UUID

/** V2 attempt metadata only. A pending dispatch never expires or retries automatically.
 * A scheduled receipt is retained until its planned date has passed plus seven days.
 * The provider remains authoritative; a scheduled receipt is not a delivery receipt. */
internal data class ProjectPostEntry(val record:OwnerPostRecord,val createdAt:Long,val changedAt:Long=createdAt,val cancelled:Boolean=false){
    init { require(createdAt>0&&changedAt>=createdAt&&(!cancelled||record.state==OwnerPostState.SCHEDULED)) }
}
internal enum class ProjectScheduleStatus { MATCHED, CHANGED, MISSING, UNCONFIRMED }
internal data class ProjectScheduleObservation(val attempt:UUID,val expectedAt:Int,val observedAt:Int?,val status:ProjectScheduleStatus)
internal object ProjectPostLedger {
    const val LIMIT=50
    const val RETENTION=604800L
    const val ENTRY_BYTES=17+OwnerPostRules.BYTES
    fun validate(entries:List<ProjectPostEntry>,account:Long){
        require(account>0&&entries.size<=LIMIT&&entries.all{it.record.accountId==account})
        require(entries.map{it.record.attempt}.distinct().size==entries.size)
        require(entries.count{it.record.state==OwnerPostState.IN_FLIGHT}<=1)
        require(entries.zipWithNext().all{(a,b)->a.createdAt>=b.createdAt})
    }
    fun retain(entries:List<ProjectPostEntry>,account:Long,now:Long,pinned:Set<UUID> = emptySet()):List<ProjectPostEntry>{
        validate(entries,account);require(now>0)
        return entries.filter{ e ->
            val anchor=if(e.cancelled)e.changedAt else maxOf(e.changedAt,e.record.scheduledAt.toLong())
            e.record.attempt in pinned || e.record.state==OwnerPostState.IN_FLIGHT || now<=anchor || now-anchor<=RETENTION
        }
    }
    fun begin(entries:List<ProjectPostEntry>,account:Long,chat:Long,at:Int,now:Long,id:UUID,pinned:Set<UUID> = emptySet()):List<ProjectPostEntry>{
        val kept=retain(entries,account,now,pinned)
        require(kept.none{it.record.state==OwnerPostState.IN_FLIGHT}&&kept.size<LIMIT)
        require(kept.none{it.record.attempt==id}&&kept.all{it.createdAt<=now})
        require(at==0||OwnerPostRules.validSchedule(at.toLong(),now))
        require(at==0||kept.none{!it.cancelled&&it.record.chatId==chat&&it.record.scheduledAt==at&&it.record.state==OwnerPostState.SCHEDULED})
        return listOf(ProjectPostEntry(OwnerPostRecord(id,account,chat,OwnerPostState.IN_FLIGHT,scheduledAt=at),now))+kept
    }
    fun finish(entries:List<ProjectPostEntry>,account:Long,id:UUID,state:OwnerPostState,message:Long,now:Long?=null):List<ProjectPostEntry>{
        validate(entries,account)
        val old=entries.single{it.record.attempt==id}
        val next=OwnerPostRules.finish(old.record,id,account,old.record.chatId,state,message)
        require(now==null||now>0)
        return entries.map{if(it==old)it.copy(record=next,changedAt=maxOf(it.changedAt,now?:it.changedAt))else it}
    }
    fun review(entries:List<ProjectPostEntry>,account:Long,id:UUID,confirmed:Boolean,now:Long?=null):List<ProjectPostEntry>{
        validate(entries,account);val old=entries.single{it.record.attempt==id}
        val next=OwnerPostRules.acknowledgeUncertain(old.record,old.record,account,confirmed)
        require(now==null||now>0)
        return entries.map{if(it==old)it.copy(record=next,changedAt=maxOf(it.changedAt,now?:it.changedAt))else it}
    }
    /** Read-only comparison. Absence is never evidence of delivery or cancellation. */
    fun observeSchedules(entries:List<ProjectPostEntry>,account:Long,chat:Long,snapshot:OwnerScheduledSnapshot):List<ProjectScheduleObservation>{
        validate(entries,account);require(chat!=0L)
        val receipts=entries.filter{!it.cancelled&&it.record.state==OwnerPostState.SCHEDULED&&it.record.chatId==chat}
        val usable=!snapshot.partial&&snapshot.accountId==account&&snapshot.chatId==chat&&snapshot.rows.size<=LIMIT&&
            snapshot.rows.all{it.messageId!=0L&&it.sendAt>0&&it.repeatSeconds>=0}&&snapshot.rows.map{it.messageId}.distinct().size==snapshot.rows.size
        return receipts.map{e->
            val r=e.record
            val row=if(usable)snapshot.rows.singleOrNull{it.messageId==r.messageId}else null
            val status=when{
                !usable||receipts.count{it.record.messageId==r.messageId}!=1->ProjectScheduleStatus.UNCONFIRMED
                row==null->ProjectScheduleStatus.MISSING
                row.sendAt!=r.scheduledAt||row.repeatSeconds!=0->ProjectScheduleStatus.CHANGED
                else->ProjectScheduleStatus.MATCHED
            }
            ProjectScheduleObservation(r.attempt,r.scheduledAt,row?.sendAt?.takeIf{status!=ProjectScheduleStatus.UNCONFIRMED},status)
        }
    }
    /** Caller must independently confirm a complete provider readback of the mutation. */
    fun changeSchedule(entries:List<ProjectPostEntry>,account:Long,chat:Long,row:OwnerScheduledRow,newAt:Int?,now:Long,outcome:ScheduleControlOutcome):List<ProjectPostEntry>{
        validate(entries,account)
        require(entries.none{it.record.state==OwnerPostState.IN_FLIGHT})
        require(row.repeatSeconds==0&&row.sendAt.toLong()-now>=300L)
        val old=entries.single{!it.cancelled&&it.record.state==OwnerPostState.SCHEDULED&&it.record.chatId==chat&&it.record.messageId==row.messageId&&it.record.scheduledAt==row.sendAt}
        require(now>=old.changedAt)
        require(if(newAt==null)outcome==ScheduleControlOutcome.CANCEL_ACKNOWLEDGED else outcome==ScheduleControlOutcome.UPDATED&&OwnerScheduleControl.validNewTime(row,newAt,now))
        return entries.map{if(it==old)old.copy(record=if(newAt==null)old.record else old.record.copy(scheduledAt=newAt),changedAt=now,cancelled=newAt==null)else it}
    }
    fun encode(entries:List<ProjectPostEntry>,account:Long):ByteArray{
        validate(entries,account)
        val b=java.nio.ByteBuffer.allocate(8+entries.size*ENTRY_BYTES).putInt(0x54504733).putInt(entries.size)
        entries.forEach{b.putLong(it.createdAt).putLong(it.changedAt).put(if(it.cancelled)1.toByte() else 0.toByte()).put(OwnerPostRules.encode(it.record))};return b.array()
    }
    fun decode(bytes:ByteArray,account:Long):List<ProjectPostEntry>{
        require(bytes.size in 8..(8+LIMIT*ENTRY_BYTES))
        val b=java.nio.ByteBuffer.wrap(bytes);require(b.int==0x54504733);val n=b.int
        require(n in 0..LIMIT&&b.remaining()==n*ENTRY_BYTES)
        return List(n){val at=b.long;val changed=b.long;val cancelled=b.get();require(cancelled in 0..1);val raw=ByteArray(OwnerPostRules.BYTES);b.get(raw);ProjectPostEntry(OwnerPostRules.decode(raw),at,changed,cancelled==1.toByte())}.also{validate(it,account)}
    }
}
