package com.nativeautoposter.pro.nativeengine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Local calendar metadata only. Neither a queued post nor a provider permission.
 * No content, session, recipient enumeration, or execution marker is stored. */
internal enum class HybridDraftState { DRAFT, PAUSED, CANCELLED }
internal data class HybridDraft(val plan:HybridPlan,val state:HybridDraftState){
    init{require(!plan.enabled)}
}
internal object HybridDraftRules{
    fun create(plan:HybridPlan)=HybridDraft(plan.copy(enabled=false),HybridDraftState.DRAFT)
    /** A cancelled record is not reactivated. Explicitly create a new ID and revision. */
    fun startNew(old:HybridDraft,expected:Long,plan:HybridPlan):HybridDraft{
        require(old.state==HybridDraftState.CANCELLED&&old.plan.revision==expected)
        require(plan.id!=old.plan.id&&plan.scope==old.plan.scope&&plan.accountId==old.plan.accountId)
        require(plan.revision==Math.addExact(expected,1L)&&!plan.enabled)
        return create(plan)
    }
    fun edit(old:HybridDraft,expected:Long,replacement:HybridPlan):HybridDraft{
        val p=old.plan
        require(old.state!=HybridDraftState.CANCELLED&&p.revision==expected)
        require(replacement.id==p.id&&replacement.scope==p.scope&&replacement.accountId==p.accountId&&replacement.chatId==p.chatId)
        require(replacement.revision==Math.addExact(p.revision,1L)&&!replacement.enabled)
        return HybridDraft(replacement,old.state)
    }
    fun transition(old:HybridDraft,expected:Long,state:HybridDraftState):HybridDraft{
        require(old.state!=HybridDraftState.CANCELLED&&old.plan.revision==expected&&state!=old.state)
        return HybridDraft(old.plan.copy(revision=Math.addExact(expected,1L),enabled=false),state)
    }
}
internal object HybridDraftCodec{
    const val MAX_BYTES=512
    private const val MAGIC=0x48594431
    private fun DataOutputStream.uuid(id:UUID){writeLong(id.mostSignificantBits);writeLong(id.leastSignificantBits)}
    private fun DataInputStream.uuid()=UUID(readLong(),readLong())
    fun encode(draft:HybridDraft):ByteArray{
        val p=draft.plan
        val zone=p.zone.id
        require(zone.length in 1..128)
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use{
            it.writeInt(MAGIC);it.uuid(p.scope.customer);it.uuid(p.scope.license);it.uuid(p.scope.slot)
            it.uuid(p.id);it.writeLong(p.accountId);it.writeLong(p.chatId);it.writeLong(p.revision);it.writeLong(p.endAt)
            it.writeByte(if(p.cadence==HybridCadence.DAILY)0 else 1);it.writeByte(p.weekday?.value?:0)
            it.writeShort(p.time.hour*60+p.time.minute);it.writeUTF(zone)
            it.writeByte(when(draft.state){HybridDraftState.DRAFT->0;HybridDraftState.PAUSED->1;HybridDraftState.CANCELLED->2})
            it.writeLong(p.startAt)
        }
        return out.toByteArray().also{require(it.size in 1..MAX_BYTES)}
    }
    fun decode(scope:AccountScope,accountId:Long,bytes:ByteArray):HybridDraft{
        require(bytes.size in 1..MAX_BYTES&&accountId>0)
        DataInputStream(ByteArrayInputStream(bytes)).use{
            require(it.readInt()==MAGIC&&it.uuid()==scope.customer&&it.uuid()==scope.license&&it.uuid()==scope.slot)
            val id=it.uuid();require(it.readLong()==accountId)
            val chat=it.readLong();val revision=it.readLong();val end=it.readLong()
            val cadence=when(it.readUnsignedByte()){0->HybridCadence.DAILY;1->HybridCadence.WEEKLY;else->error("STORAGE")}
            val day=it.readUnsignedByte().let{d->if(d==0)null else DayOfWeek.of(d)}
            val minute=it.readUnsignedShort();require(minute in 0..1439)
            val zone=it.readUTF();require(zone.length in 1..128)
            val state=when(it.readUnsignedByte()){0->HybridDraftState.DRAFT;1->HybridDraftState.PAUSED;2->HybridDraftState.CANCELLED;else->error("STORAGE")}
            // Existing v1 files omitted the first occurrence. Keep them readable;
            // require an explicit new dated revision before arming reminders.
            val start=when(it.available()){0->1L;8->it.readLong();else->error("STORAGE")}
            require(it.read()==-1)
            return HybridDraft(HybridPlan(id,scope,accountId,chat,cadence,day,LocalTime.of(minute/60,minute%60),ZoneId.of(zone),revision,false,end,start),state)
        }
    }
}
