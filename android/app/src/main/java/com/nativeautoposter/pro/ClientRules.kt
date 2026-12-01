package com.nativeautoposter.pro

import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

internal object ClientRules {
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
