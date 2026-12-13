package com.nativeautoposter.pro.nativeengine

fun main() {
    val a="00000000-0000-4000-8000-000000000001"
    val b="00000000-0000-4000-8000-000000000002"
    fun row(n:Int,device:String=a,state:String="available")=ProjectSlotRow("00000000-0000-4000-8000-"+n.toString().padStart(12,'0'),device,state)
    var passed=0
    fun test(name:String, f:()->Unit){f();println("PASS $name");passed++}
    fun reject(f:()->Unit){check(runCatching(f).isFailure)}
    fun snap(rows:List<ProjectSlotRow>,limit:Int=5,used:Int=rows.size,free:Int=(limit-used).coerceAtLeast(0),expected:Int=limit)=ProjectSlotSnapshot.validate(a,expected,limit,used,free,rows)
    for(n in listOf(5,10,15,20,30))test("package $n"){check(snap(emptyList(),n).available==n)}
    test("global usage, local management"){val s=snap(listOf(row(1),row(2,b)));check(s.used==2&&s.available==3&&s.local.map{it.id}==listOf(row(1).id))}
    test("all slots remote"){val s=snap(listOf(row(1,b)));check(s.local.isEmpty()&&s.used==1)}
    test("downgrade over capacity"){val s=snap((1..10).map{row(it,state="blocked")});check(s.available==0&&s.used==10)}
    test("duplicate slots rejected"){reject{snap(listOf(row(1),row(1,b)))}}
    test("unknown state rejected"){reject{snap(listOf(row(1,state="unknown")))}}
    test("malformed device rejected"){reject{snap(listOf(row(1,"bad")))}}
    test("malformed slot rejected"){reject{snap(listOf(row(1).copy(id="bad")))}}
    test("count mismatch rejected"){reject{snap(listOf(row(1)),used=2)}}
    test("available mismatch rejected"){reject{snap(listOf(row(1)),free=5)}}
    test("lease package mismatch rejected"){reject{snap(emptyList(),limit=10,expected=5)}}
    test("unsupported package rejected"){reject{snap(emptyList(),limit=7)}}
    test("over thirty rejected"){reject{snap((1..31).map{row(it)},limit=30)}}
    test("pending release preserved"){check(snap(listOf(row(1,state="release-pending"))).local.single().state=="release-pending")}
    test("view current entitlement"){check(ProjectSlotView(snap(emptyList()),1,1).validFor(1,1,5))}
    test("view rejects old foreground"){check(!ProjectSlotView(snap(emptyList()),1,1).validFor(3,1,5))}
    test("view rejects changed revision"){check(!ProjectSlotView(snap(emptyList()),1,1).validFor(1,2,5))}
    test("view rejects changed package"){check(!ProjectSlotView(snap(emptyList()),1,1).validFor(1,1,10))}
    test("view rejects background token"){reject{ProjectSlotView(snap(emptyList()),2,1)}}
    test("view capacity is global"){check(!ProjectSlotView(snap((1..5).map{row(it,b)}),1,1).canAllocate())}
    println("$passed checks passed; pure Kotlin only, no Android or live server test.")
}
