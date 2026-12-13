package com.nativeautoposter.pro.nativeengine
import java.time.*
import java.util.UUID
fun main(){
    var n=0
    fun test(name:String,run:()->Unit){run();n++;println("PASS $name")}
    val id=UUID.randomUUID();val now=1790000000L
    fun record(state:OwnerPostState):ProjectPostEntry=ProjectPostEntry(OwnerPostRecord(id,42,-100,state,if(state in setOf(OwnerPostState.SENT,OwnerPostState.SCHEDULED))123 else 0,if(state==OwnerPostState.SCHEDULED)(now+600).toInt() else 0),now)
    val image=ProjectMediaRules.fileName(id,OwnerMediaKind.PHOTO)
    test("media feature mapping and schedule feature"){check(ProjectMediaRules.operation(null,0)==CommercialOperation.TEXT);check(ProjectMediaRules.operation(OwnerMediaKind.PHOTO,0)==CommercialOperation.PHOTO);check(ProjectMediaRules.operation(OwnerMediaKind.VIDEO,1)==CommercialOperation.ONCE_VIDEO);check(ProjectMediaRules.operation(OwnerMediaKind.PHOTO,1)==CommercialOperation.ONCE_PHOTO)}
    test("media entitlement denies text-only license"){check(!CommercialOperationRules.allows(1,CommercialOperation.PHOTO));check(!CommercialOperationRules.allows(2,CommercialOperation.ONCE_VIDEO));check(CommercialOperationRules.allows(6,CommercialOperation.ONCE_VIDEO))}
    test("media caption and schedule limits"){check(CommercialContentRules.valid("",CommercialOperation.PHOTO,0,now));check(!CommercialContentRules.valid("a".repeat(1025),CommercialOperation.VIDEO,0,now));check(!CommercialContentRules.valid("a\u0000",CommercialOperation.PHOTO,0,now));check(!CommercialContentRules.valid("",CommercialOperation.ONCE_VIDEO,(now+299).toInt(),now));check(CommercialContentRules.valid("",CommercialOperation.ONCE_VIDEO,(now+300).toInt(),now))}
    test("photo MIME and file bounds"){check(OwnerMediaRules.acceptsMime(OwnerMediaKind.PHOTO,"image/png"));check(!OwnerMediaRules.acceptsMime(OwnerMediaKind.PHOTO,"image/svg+xml"));check(!OwnerMediaRules.validSize(OwnerMediaKind.PHOTO,OwnerMediaRules.PHOTO_BYTES+1));check(!OwnerMediaRules.validPhoto(10000,1))}
    test("video MIME and file bounds"){check(OwnerMediaRules.acceptsMime(OwnerMediaKind.VIDEO,"video/mp4"));check(!OwnerMediaRules.acceptsMime(OwnerMediaKind.VIDEO,"video/webm"));check(!OwnerMediaRules.validSize(OwnerMediaKind.VIDEO,0));check(!OwnerMediaRules.validVideo(4097,100,1000));check(!OwnerMediaRules.validVideo(1080,1920,600000001))}
    test("selection tied to current slot and content URI"){check(ProjectMediaRules.selectedFor("a","a","content"));check(!ProjectMediaRules.selectedFor("a","b","content"));check(!ProjectMediaRules.selectedFor("a","a","file"));check(!ProjectMediaRules.selectedFor("a",null,"content"))}
    test("staging path only canonical UUID filename"){check(ProjectMediaRules.attempt(image)==id);check(ProjectMediaRules.attempt("../$image")==null);check(ProjectMediaRules.attempt("$id.txt")==null);check(ProjectMediaRules.attempt("$id.mp4")==id)}
    test("unknown and uncertain media preserved"){check(!ProjectMediaRules.mayClean(image,emptyList()));check(!ProjectMediaRules.mayClean(image,listOf(record(OwnerPostState.IN_FLIGHT))));check(!ProjectMediaRules.mayClean(image,listOf(record(OwnerPostState.REVIEWED_UNCERTAIN))))}
    test("only terminal known receipt cleanup"){for(s in listOf(OwnerPostState.SENT,OwnerPostState.SCHEDULED,OwnerPostState.FAILED,OwnerPostState.NOT_DISPATCHED))check(ProjectMediaRules.mayClean(image,listOf(record(s))))}
    test("single staged file bound"){check(ProjectMediaRules.canStage(emptyList()));check(!ProjectMediaRules.canStage(listOf(image)))}
    test("strict local time"){check(ProjectReviewRules.parseTime("18:00")==LocalTime.of(18,0));check(ProjectReviewRules.parseTime("24:00")==null);check(ProjectReviewRules.parseTime("9:00")==null)}
    val zone=ZoneId.of("Asia/Dhaka");val start=ZonedDateTime.of(2026,12,13,15,0,0,0,zone).toEpochSecond()
    val daily=ProjectReviewPlan(LocalTime.of(18,0),null,zone,start,start+30*86400)
    test("daily review is local calendar time"){check(ProjectReviewRules.next(daily,start)==start+10800);check(ProjectReviewRules.next(daily,start+10800)==start+10800+86400)}
    test("weekly review skips other days"){val weekly=daily.copy(weekday=DayOfWeek.SUNDAY);check(ProjectReviewRules.next(weekly,start+10800)==start+10800+7*86400)}
    test("review window and dedup"){val t=start+10800;check(ProjectReviewRules.due(daily,start,0)==null);check(ProjectReviewRules.due(daily,t-3600,0)==t);check(ProjectReviewRules.due(daily,t-3600,t)==null)}
    test("no missed occurrence catchup or late reminder"){check(ProjectReviewRules.due(daily,start+10800+1,0)==null);check(ProjectReviewRules.next(daily,start-1)==null);check(ProjectReviewRules.next(daily,daily.end)==null)}
    test("bounded plan duration"){check(runCatching{daily.copy(end=start+31*86400)}.isFailure)}
    test("DST nonexistent local time skipped"){val z=ZoneId.of("America/New_York");val at=ZonedDateTime.of(2026,3,8,0,0,0,0,z).toEpochSecond();val p=ProjectReviewPlan(LocalTime.of(2,30),null,z,at,at+86400*3);check(Instant.ofEpochSecond(checkNotNull(ProjectReviewRules.next(p,at))).atZone(z).toLocalDate()==LocalDate.of(2026,3,9))}
    test("only canonical staged names pin receipts"){check(ProjectMediaRules.pinnedAttempts(listOf(image,"$id.mp4","../$image","bad"))==setOf(id));check(ProjectMediaRules.pinnedAttempts(emptyList()).isEmpty())}
    test("reviewed local discard requires closure and consent"){
        val rows=listOf(record(OwnerPostState.REVIEWED_UNCERTAIN))
        check(ProjectMediaRules.mayDiscardReviewed(image,rows,42,true,true))
        check(!ProjectMediaRules.mayDiscardReviewed(image,rows,42,false,true))
        check(!ProjectMediaRules.mayDiscardReviewed(image,rows,42,true,false))
    }
    test("discard refuses wrong account unknown or unreviewed media"){
        check(!ProjectMediaRules.mayDiscardReviewed(image,listOf(record(OwnerPostState.REVIEWED_UNCERTAIN)),43,true,true))
        check(!ProjectMediaRules.mayDiscardReviewed(image,emptyList(),42,true,true))
        check(!ProjectMediaRules.mayDiscardReviewed(image,listOf(record(OwnerPostState.IN_FLIGHT)),42,true,true))
        check(!ProjectMediaRules.mayDiscardReviewed("../$image",listOf(record(OwnerPostState.REVIEWED_UNCERTAIN)),42,true,true))
    }
    println("$n/$n PASS (pure JVM; no device or provider I/O)")
}
