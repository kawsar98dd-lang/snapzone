package com.nativeautoposter.pro.nativeengine
import java.util.UUID
fun main(){
    val now=1_790_000_000L;val account=42L;val chat=-100L
    fun id()=UUID.randomUUID()
    fun entry(at:Int=0)=ProjectPostLedger.begin(emptyList(),account,chat,at,now,id())
    var count=0
    fun test(name:String,block:()->Unit){block();count++;println("PASS $name")}
    fun denied(block:()->Unit){check(runCatching(block).isFailure)}
    test("atomic journal starts in flight"){check(entry().single().record.state==OwnerPostState.IN_FLIGHT)}
    test("pending blocks duplicate attempt"){denied{ProjectPostLedger.begin(entry(),account,chat,0,now+1,id())}}
    test("pending never expires"){check(ProjectPostLedger.retain(entry(),account,now+9999999).size==1)}
    test("sent receipt exact identity"){val e=entry();check(ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SENT,12).single().record.messageId==12L)}
    test("wrong account denied"){denied{ProjectPostLedger.validate(entry(),99)}}
    test("unknown attempt denied"){denied{ProjectPostLedger.finish(entry(),account,id(),OwnerPostState.SENT,1)}}
    test("zero message cannot confirm"){val e=entry();denied{ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SENT,0)}}
    test("one time schedule bounds"){denied{entry((now+299).toInt())};denied{entry((now+604801).toInt())};check(entry((now+300).toInt()).size==1)}
    test("schedule receipt is not immediate send"){val e=entry((now+600).toInt());denied{ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SENT,1)}}
    test("scheduled receipt kept past due date"){val at=(now+600).toInt();val e=entry(at);val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SCHEDULED,1);check(ProjectPostLedger.retain(f,account,at.toLong()+604800).size==1);check(ProjectPostLedger.retain(f,account,at.toLong()+604801).isEmpty())}
    test("same schedule target time denied"){val at=(now+600).toInt();val e=entry(at);val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SCHEDULED,1);denied{ProjectPostLedger.begin(f,account,chat,at,now+1,id())}}
    test("terminal seven day boundary"){val e=entry();val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.FAILED,0);check(ProjectPostLedger.retain(f,account,now+604800).size==1);check(ProjectPostLedger.retain(f,account,now+604801).isEmpty())}
    test("clock rollback fails closed for new attempt"){val e=entry();val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.NOT_DISPATCHED,0);denied{ProjectPostLedger.begin(f,account,chat,0,now-1,id())}}
    test("uncertain review requires confirmation"){val e=entry();denied{ProjectPostLedger.review(e,account,e[0].record.attempt,false)};val f=ProjectPostLedger.review(e,account,e[0].record.attempt,true);check(f[0].record.state==OwnerPostState.REVIEWED_UNCERTAIN&&f[0].record.messageId==0L)}
    test("history bound denies rather than evicts"){val full=(0L until 50).map{ProjectPostEntry(OwnerPostRecord(id(),account,chat,OwnerPostState.FAILED),now-it)};denied{ProjectPostLedger.begin(full,account,chat,0,now+1,id())}}
    test("binary round trip"){val e=entry();check(ProjectPostLedger.decode(ProjectPostLedger.encode(e,account),account)==e)}
    test("truncated or trailing bytes denied"){val b=ProjectPostLedger.encode(entry(),account);denied{ProjectPostLedger.decode(b.copyOf(b.size-1),account)};denied{ProjectPostLedger.decode(b+byteArrayOf(0),account)}}
    test("cross identity binary denied"){denied{ProjectPostLedger.decode(ProjectPostLedger.encode(entry(),account),99)}}
    test("duplicate attempt IDs denied"){val e=entry();denied{ProjectPostLedger.encode(e+e,account)}}
    test("schedule collision partial snapshot denied"){check(!OwnerScheduleControl.noTimeConflict(OwnerScheduledSnapshot(account,chat,emptyList(),true),null,123));check(!OwnerScheduleControl.noTimeConflict(OwnerScheduledSnapshot(account,chat,listOf(OwnerScheduledRow(1,123,0)),false),null,123))}
    test("schedule edit requires provider readback"){
        val at=(now+600).toInt();val e=entry(at);val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SCHEDULED,1);val row=OwnerScheduledRow(1,at,0)
        denied{ProjectPostLedger.changeSchedule(f,account,chat,row,at+600,now+1,ScheduleControlOutcome.UNCONFIRMED)}
        val changed=ProjectPostLedger.changeSchedule(f,account,chat,row,at+600,now+1,ScheduleControlOutcome.UPDATED)
        check(changed[0].record.scheduledAt==at+600&&changed[0].changedAt==now+1&&!changed[0].cancelled)
    }
    test("schedule cancellation stays historical and frees time"){
        val at=(now+600).toInt();val e=entry(at);val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SCHEDULED,1);val row=OwnerScheduledRow(1,at,0)
        val cancelled=ProjectPostLedger.changeSchedule(f,account,chat,row,null,now+1,ScheduleControlOutcome.CANCEL_ACKNOWLEDGED)
        check(cancelled[0].cancelled&&ProjectPostLedger.begin(cancelled,account,chat,at,now+2,id()).size==2)
        check(ProjectPostLedger.decode(ProjectPostLedger.encode(cancelled,account),account)==cancelled)
        check(ProjectPostLedger.retain(cancelled,account,now+604802).isEmpty())
    }
    test("foreign or changed schedule denied"){
        val at=(now+600).toInt();val e=entry(at);val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.SCHEDULED,1)
        denied{ProjectPostLedger.changeSchedule(f,account,chat,OwnerScheduledRow(2,at,0),null,now+1,ScheduleControlOutcome.CANCEL_ACKNOWLEDGED)}
        denied{ProjectPostLedger.changeSchedule(f,account,chat,OwnerScheduledRow(1,at+1,0),null,now+1,ScheduleControlOutcome.CANCEL_ACKNOWLEDGED)}
        denied{ProjectPostLedger.changeSchedule(f,account,chat,OwnerScheduledRow(1,at,10),null,now+1,ScheduleControlOutcome.CANCEL_ACKNOWLEDGED)}
        denied{ProjectPostLedger.changeSchedule(f,account,chat,OwnerScheduledRow(1,at,0),null,now+301,ScheduleControlOutcome.CANCEL_ACKNOWLEDGED)}
    }
    test("terminal retention starts at completion, not creation"){
        val e=entry();val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.FAILED,0,now+700000)
        check(f[0].changedAt==now+700000);check(ProjectPostLedger.retain(f,account,now+700000+604800).size==1)
        check(ProjectPostLedger.retain(f,account,now+700000+604801).isEmpty())
    }
    test("manual review retention starts at review and preserves uncertainty"){
        val e=entry();val f=ProjectPostLedger.review(e,account,e[0].record.attempt,true,now+700000)
        check(f[0].changedAt==now+700000&&f[0].record.state==OwnerPostState.REVIEWED_UNCERTAIN)
        check(ProjectPostLedger.retain(f,account,now+700001).size==1)
    }
    test("staged media pins old receipt across history and new attempt"){
        val e=entry();val attempt=e[0].record.attempt;val f=ProjectPostLedger.finish(e,account,attempt,OwnerPostState.FAILED,0,now)
        check(ProjectPostLedger.retain(f,account,now+700000,setOf(attempt))==f)
        check(ProjectPostLedger.begin(f,account,chat,0,now+700000,id(),setOf(attempt)).size==2)
        check(ProjectPostLedger.retain(f,account,now+700000).isEmpty())
    }
    test("clock rollback cannot shorten completion anchor"){
        val e=entry();val f=ProjectPostLedger.finish(e,account,e[0].record.attempt,OwnerPostState.NOT_DISPATCHED,0,now-10)
        check(f[0].changedAt==now);denied{ProjectPostLedger.review(e,account,e[0].record.attempt,true,0)}
    }
    val scheduleAt=(now+600).toInt()
    val initial=entry(scheduleAt)
    val receipt=ProjectPostLedger.finish(initial,account,initial[0].record.attempt,OwnerPostState.SCHEDULED,1)
    fun observe(rows:List<OwnerScheduledRow>,partial:Boolean=false,acct:Long=account,room:Long=chat,entries:List<ProjectPostEntry> = receipt)=ProjectPostLedger.observeSchedules(entries,account,chat,OwnerScheduledSnapshot(acct,room,rows,partial))
    val matching=OwnerScheduledRow(1,scheduleAt,0)
    test("schedule exact readback matched"){check(observe(listOf(matching)).single().status==ProjectScheduleStatus.MATCHED)}
    test("schedule time divergence explicit"){val o=observe(listOf(matching.copy(sendAt=scheduleAt+60))).single();check(o.status==ProjectScheduleStatus.CHANGED&&o.observedAt==scheduleAt+60)}
    test("repeat change cannot be edited"){check(observe(listOf(matching.copy(repeatSeconds=60))).single().status==ProjectScheduleStatus.CHANGED)}
    test("absence not delivery or cancellation"){val o=observe(emptyList()).single();check(o.status==ProjectScheduleStatus.MISSING&&o.observedAt==null&&!receipt.single().cancelled)}
    test("partial readback not authoritative"){check(observe(listOf(matching),true).single().status==ProjectScheduleStatus.UNCONFIRMED)}
    test("cross account and chat snapshot unconfirmed"){check(observe(listOf(matching),acct=99).single().status==ProjectScheduleStatus.UNCONFIRMED);check(observe(listOf(matching),room=-200).single().status==ProjectScheduleStatus.UNCONFIRMED)}
    test("duplicate or malformed provider rows unconfirmed"){check(observe(listOf(matching,matching)).single().status==ProjectScheduleStatus.UNCONFIRMED);check(observe(listOf(matching.copy(sendAt=0))).single().status==ProjectScheduleStatus.UNCONFIRMED)}
    test("duplicate local message receipts unconfirmed"){val duplicate=receipt.single().copy(record=receipt.single().record.copy(attempt=id()));check(observe(listOf(matching),entries=receipt+duplicate).all{it.status==ProjectScheduleStatus.UNCONFIRMED})}
    test("cancelled receipt excluded from readback"){check(observe(emptyList(),entries=listOf(receipt.single().copy(cancelled=true))).isEmpty())}
    test("readback never changes stored history"){val before=ProjectPostLedger.encode(receipt,account);observe(emptyList());observe(listOf(matching.copy(sendAt=scheduleAt+60)));check(before.contentEquals(ProjectPostLedger.encode(receipt,account)))}
    println("$count/$count PASS (JVM pure rules; not Android or Telegram runtime)")
}
