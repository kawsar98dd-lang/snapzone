package com.nativeautoposter.pro

import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

internal object ClientRules {
    // The separately signed, debuggable owner Review app permits full screen capture.
    // Never grant this exception to CI debug, staging, or production packages.
    fun allowAllScreenshots(debug:Boolean, packageName:String):Boolean =
        debug && packageName=="com.nativeautoposter.pro.review"

    // Fail closed for all non-debug builds, sensitive pages, input and active operations.
    fun secureScreen(debug:Boolean, review:Boolean, enrolled:Boolean, page:String, inputPresent:Boolean, busy:Boolean):Boolean {
        if(!debug || !review || busy || inputPresent) return true
        return if(enrolled) page !in setOf("Home","Analytics","Health","Diagnostics","More","Settings") else page !in setOf("Home","Diagnostics","Settings")
    }
    fun safeFailure(code:String):String = if(code in setOf("API_ERROR","AUTH_EXPIRED","CONFLICT","DEPLOYMENT_MISMATCH","DNS_FAILURE","INVALID_API_RESPONSE","INVALID_API_URL","INVALID_REQUEST","INVALID_SCHEDULE_TIME","LICENSE_EXPIRED","LICENSE_INVALID","MEDIA_DISABLED","NETWORK_FAILURE","NETWORK_TIMEOUT","NOT_FOUND","NOT_IMPLEMENTED","PERMISSION_DENIED","QUOTA_EXCEEDED","RATE_LIMITED","SESSION_STORAGE_FAILED","TELEGRAM_AUTH_REQUIRED","TLS_FAILURE")) code else "API_ERROR"
    fun origin(raw: String): String {
        val u = URI(raw.trim().trimEnd('/'))
        require(u.scheme == "https" && u.host != null && u.userInfo == null &&
            u.query == null && u.fragment == null && u.path.isNullOrEmpty() &&
            (u.port == -1 || u.port in 1..65535))
        return u.toASCIIString()
    }
    fun cursor(value: String): String? {
        if (value.isBlank() || value == "null") return null
        require(value.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")))
        return UUID.fromString(value).toString()
    }
    fun due(value: String, now: Long): Long {
        val parsed = LocalDateTime.parse(value.trim(), DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT))
            .atZone(ZoneId.of("Asia/Dhaka")).toEpochSecond()
        require(parsed > now && parsed <= now + 31_536_000)
        return parsed
    }
    fun version(value: Int): Int { require(value > 0); return value }
}
