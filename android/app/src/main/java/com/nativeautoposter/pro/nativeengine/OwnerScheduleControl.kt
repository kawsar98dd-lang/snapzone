package com.nativeautoposter.pro.nativeengine

internal enum class ScheduleControlOutcome { UPDATED, CANCEL_ACKNOWLEDGED, UNCONFIRMED }
internal object OwnerScheduleControl {
    /** Keep a safety margin before publication; don't modify recurring or album posts. */
    fun eligible(account:Long,chat:Long,row:OwnerScheduledRow,history:List<OwnerPostRecord>,now:Long):Boolean =
        account>0 && chat!=0L && row.messageId!=0L && row.repeatSeconds==0 &&
        now>0 && row.sendAt.toLong()-now>=300L &&
        history.any{it.accountId==account && it.chatId==chat && it.messageId==row.messageId && it.state==OwnerPostState.SCHEDULED}
    /** A reschedule changes exactly the existing entry, not a second entry.
     * Refuse a known overlapping time; incomplete provider snapshots cannot prove absence. */
    fun noTimeConflict(snapshot:OwnerScheduledSnapshot,exceptId:Long?,at:Int):Boolean =
        !snapshot.partial&&at>0&&snapshot.rows.none{it.messageId!=exceptId&&it.sendAt==at}
    /** Report success only from a complete, matching provider snapshot.
     * An OK command alone cannot establish its effect. */
    fun outcome(account:Long,chat:Long,expected:OwnerScheduledRow,newAt:Int?,after:OwnerScheduledSnapshot):ScheduleControlOutcome {
        if(account<=0||chat==0L||expected.messageId==0L||after.partial||after.accountId!=account||after.chatId!=chat)
            return ScheduleControlOutcome.UNCONFIRMED
        val matches=after.rows.filter{it.messageId==expected.messageId}
        return if(newAt==null&&matches.isEmpty())ScheduleControlOutcome.CANCEL_ACKNOWLEDGED
            else if(newAt!=null&&newAt>0&&newAt!=expected.sendAt&&matches.singleOrNull()==expected.copy(sendAt=newAt))ScheduleControlOutcome.UPDATED
            else ScheduleControlOutcome.UNCONFIRMED
    }
    fun same(expected:OwnerScheduledRow,current:OwnerScheduledRow)=expected==current
    fun validNewTime(row:OwnerScheduledRow,at:Int,now:Long)=
        at!=row.sendAt && OwnerPostRules.validSchedule(at.toLong(),now)
}
