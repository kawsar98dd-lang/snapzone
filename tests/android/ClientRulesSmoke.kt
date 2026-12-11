package com.nativeautoposter.pro

import java.time.Instant

fun main() {
    var total=0
    fun test(name:String, f:()->Unit){f();total++;println("PASS $name")}
    fun invalid(f:()->Any?){check(runCatching(f).isFailure)}
    test("HTTPS origin") { check(ClientRules.origin(" https://example.test/ ")=="https://example.test") }
    test("custom HTTPS port") { check(ClientRules.origin("https://example.test:8443")=="https://example.test:8443") }
    test("reject cleartext") { invalid { ClientRules.origin("http://example.test") } }
    test("reject embedded credentials") { invalid { ClientRules.origin("https://user:password@example.test") } }
    test("reject path") { invalid { ClientRules.origin("https://example.test/api") } }
    test("reject query and fragment") { invalid { ClientRules.origin("https://example.test?x=y") }; invalid { ClientRules.origin("https://example.test#x") } }
    test("reject invalid port") { invalid { ClientRules.origin("https://example.test:99999") } }
    test("cursor null") { check(ClientRules.cursor("null")==null);check(ClientRules.cursor("")==null) }
    test("cursor canonical") { check(ClientRules.cursor("ABCDEFAB-1234-1234-1234-123456789ABC")=="abcdefab-1234-1234-1234-123456789abc") }
    test("reject cursor injection") { invalid { ClientRules.cursor("bad&limit=100") };invalid { ClientRules.cursor("1-1-1-1-1") } }
    val now=Instant.parse("2026-12-01T00:00:00Z").epochSecond
    test("Dhaka conversion") { check(ClientRules.due("2026-12-01 07:00",now)==now+3600) }
    test("reject past") { invalid { ClientRules.due("2026-12-01 05:59",now) } }
    test("reject impossible date") { invalid { ClientRules.due("2027-02-30 07:00",now) } }
    test("reject more than one year") { invalid { ClientRules.due("2028-01-01 07:00",now) } }
    test("version positive") { check(ClientRules.version(1)==1);invalid { ClientRules.version(0) } }
    test("blank welcome screenshot allowed in debug") {check(!ClientRules.secureScreen(true,true,false,"Home",false,false))}
    test("safe enrolled pages screenshot allowed") {for(p in listOf("Home","Analytics","Health","Diagnostics"))check(!ClientRules.secureScreen(true,true,true,p,false,false))}
    test("private pages always protected") {for(p in listOf("Accounts","Profile","Payments","Posts","Groups","Media","Templates","Schedule","Activity","Subscription","Schedule history","unknown"))check(ClientRules.secureScreen(true,true,true,p,false,false))}
    test("release and staging fail closed") {for(r in listOf(false,true))for(e in listOf(false,true))for(p in listOf("Home","Accounts","Diagnostics"))check(ClientRules.secureScreen(false,r,e,p,false,false))}
    test("only owner review can capture all screens") {
        check(ClientRules.allowAllScreenshots(true,"com.nativeautoposter.pro.review"))
        check(!ClientRules.allowAllScreenshots(false,"com.nativeautoposter.pro.review"))
        for(p in listOf("com.nativeautoposter.pro","com.nativeautoposter.pro.dev","com.nativeautoposter.pro.staging","com.nativeautoposter.pro.review.fake"))check(!ClientRules.allowAllScreenshots(true,p))
    }
    test("persistent customer foreground screenshot policy") {
        val pkg="com.nativeautoposter.pro.customer"
        check(ClientRules.allowAllScreenshots(false,pkg,false,true))
        check(!ClientRules.allowAllScreenshots(false,pkg,false,false))
        check(!ClientRules.allowAllScreenshots(true,pkg,false,true))
        for(other in listOf("com.nativeautoposter.pro","com.nativeautoposter.pro.staging","com.nativeautoposter.pro.dev","com.nativeautoposter.pro.customer.fake","")) {
            check(!ClientRules.allowAllScreenshots(false,other,false,true))
        }
    }
    test("review switch off") {check(ClientRules.secureScreen(true,false,false,"Home",false,false))}
    test("input and pending operation protected") {for(e in listOf(false,true))for(p in listOf("Home","Diagnostics")){check(ClientRules.secureScreen(true,true,e,p,true,false));check(ClientRules.secureScreen(true,true,e,p,false,true))}}
    test("safe error codes only") {check(ClientRules.safeFailure("AUTH_EXPIRED")=="AUTH_EXPIRED");check(ClientRules.safeFailure("SECRET_UNKNOWN")=="API_ERROR");check(ClientRules.safeFailure("https://secret.test")=="API_ERROR")}
    println("$total pure Kotlin smoke tests passed")
}
