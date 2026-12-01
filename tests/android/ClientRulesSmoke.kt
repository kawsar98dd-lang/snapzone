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
    println("$total pure Kotlin smoke tests passed")
}
