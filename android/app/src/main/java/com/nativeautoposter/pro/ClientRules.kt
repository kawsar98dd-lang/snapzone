package com.nativeautoposter.pro

import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

internal object ClientRules {
    // Owner-requested persistent foreground capture policy for the exact customer variant.
    // No timer, preference, lease or screen-specific condition can re-enable FLAG_SECURE there.
    // Existing review/pilot exceptions and unrelated release/staging policy remain unchanged.
    fun allowAllScreenshots(debug:Boolean, packageName:String, ownerLivePilot:Boolean=false, commercialCandidate:Boolean=false):Boolean =
        (debug && packageName=="com.nativeautoposter.pro.review") ||
            (!debug && ownerLivePilot && packageName=="com.nativeautoposter.pro.pilot") ||
            (!debug && commercialCandidate && packageName=="com.nativeautoposter.pro.customer")

    // Screen security requests for other variants; MainActivity applies the explicit capture policy above.
    fun secureScreen(debug:Boolean, review:Boolean, enrolled:Boolean, page:String, inputPresent:Boolean, busy:Boolean):Boolean {
        if(!debug || !review || busy || inputPresent) return true
        return if(enrolled) page !in setOf("Home","Analytics","Health","Diagnostics","More","Settings") else page !in setOf("Home","Diagnostics","Settings")
    }
    // Never store or log this one-time owner credential.
    class OwnerSetup(val origin:String,val pin:String,val invitation:String)
    fun ownerSetup(raw:String):OwnerSetup {
        require(raw.length<=600)
        val parts=raw.trim().split('|')
        require(parts.size==4 && parts[0]=="AP1")
        val url=origin(parts[1])
        val pin=parts[2].lowercase()
        require(pin.matches(Regex("[0-9a-f]{64}")))
        require(parts[3].matches(Regex("[A-Za-z0-9_-]{43,128}")))
        return OwnerSetup(url,pin,parts[3])
    }
    fun ownerAuthError(code:String):String = if(code in setOf("DENIED","EXPIRED","TELEGRAM_CODE_UNAVAILABLE","CODE_REJECTED_OR_UNAVAILABLE","PASSWORD_REJECTED_OR_UNAVAILABLE","ACCOUNT_ALREADY_CONNECTED","ACCOUNT_QUARANTINED","SESSION_SAVE_FAILED_REVOKE_IN_TELEGRAM","AUTHORIZATION_NOT_CONFIRMED","INVALID_STATE"))code else "INVALID_OR_UNAVAILABLE"
    fun ownerAuthInput(url:String,pin:String,invite:String,phone:String):Boolean =
        runCatching{origin(url)}.isSuccess && pin.replace(":","").matches(Regex("[0-9a-fA-F]{64}")) && invite.matches(Regex("[A-Za-z0-9_-]{43,128}")) && phone.matches(Regex("[+][1-9][0-9]{6,14}"))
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
