package com.nativeautoposter.pro.nativeengine

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** Local calendar assistance only. Never enqueues, sends, or creates a recurring job. */
internal object OwnerSchedulePlanner {
    private val dateFormat=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT)
    private val timeFormat=DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT)
    private fun uniqueEpoch(local:LocalDateTime,zone:ZoneId):Long? {
        val offsets=zone.rules.getValidOffsets(local)
        // Reject DST gaps and repeated local times rather than silently moving a post.
        return offsets.singleOrNull()?.let {local.toEpochSecond(it)}
    }
    fun parseOnce(text:String,zone:ZoneId):Long? = runCatching{
        uniqueEpoch(LocalDateTime.parse(text,dateFormat),zone)
    }.getOrNull()
    fun next(time:String,weekday:DayOfWeek?,now:Long,zone:ZoneId):Long? = runCatching{
        require(now>0)
        val localTime=LocalTime.parse(time,timeFormat)
        val today=Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
        (0L..7L).asSequence().map{today.plusDays(it)}
            .filter{weekday==null || it.dayOfWeek==weekday}
            .mapNotNull{uniqueEpoch(it.atTime(localTime),zone)}
            .firstOrNull{OwnerPostRules.validSchedule(it,now)}
    }.getOrNull()
    fun display(at:Long,zone:ZoneId):String=Instant.ofEpochSecond(at).atZone(zone).format(dateFormat)
}
internal object OwnerIdlePolicy {
    const val GRACE_MS=120_000L
    fun mayClose(stage:AuthStage,busy:Boolean,posting:Boolean,reading:Boolean,restoring:Boolean):Boolean =
        stage==AuthStage.READY && !busy && !posting && !reading && !restoring
}
