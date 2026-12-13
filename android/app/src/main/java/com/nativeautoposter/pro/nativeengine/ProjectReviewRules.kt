package com.nativeautoposter.pro.nativeengine

import java.time.*

/** Generic local review notification; never queues a provider action. */
internal data class ProjectReviewPlan(val time:LocalTime,val weekday:DayOfWeek?,val zone:ZoneId,val start:Long,val end:Long){
    init { require(time.second==0&&time.nano==0&&start>0&&end>start&&end-start<=30L*86400&&end<=Int.MAX_VALUE.toLong()) }
}
internal object ProjectReviewRules {
    fun parseTime(s:String):LocalTime?=runCatching{require(s.matches(Regex("[0-9]{2}:[0-9]{2}")));LocalTime.parse(s)}.getOrNull()
    fun next(p:ProjectReviewPlan,now:Long):Long?{
        if(now<p.start||now>=p.end)return null
        val today=Instant.ofEpochSecond(now).atZone(p.zone).toLocalDate()
        for(i in 0L..8L){
            val date=today.plusDays(i)
            if(p.weekday!=null&&date.dayOfWeek!=p.weekday)continue
            val local=LocalDateTime.of(date,p.time)
            val offset=p.zone.rules.getValidOffsets(local).singleOrNull()?:continue
            val at=local.toEpochSecond(offset)
            if(at in p.start..p.end&&at-now>=300L)return at
        }
        return null
    }
    fun due(p:ProjectReviewPlan,now:Long,last:Long)=next(p,now)?.takeIf{it>last&&it-now<=7200L}
}
