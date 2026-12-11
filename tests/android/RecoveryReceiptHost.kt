import com.nativeautoposter.pro.nativeengine.*
import java.util.UUID
fun main(){
    val id=UUID.randomUUID()
    val r=OwnerPostRecord(id,42,-100,OwnerPostState.NOT_DISPATCHED)
    check(OwnerPostHistory.mergeCurrent(r,listOf(r),42)==listOf(r))
    check(runCatching{OwnerPostHistory.mergeCurrent(r.copy(state=OwnerPostState.IN_FLIGHT),listOf(r),42)}.isFailure)
    check(runCatching{OwnerPostHistory.mergeCurrent(null,listOf(r),42)}.isFailure)
    check(runCatching{OwnerPostHistory.mergeCurrent(r,emptyList(),43)}.isFailure)
    val pending=r.copy(attempt=UUID.randomUUID(),state=OwnerPostState.IN_FLIGHT)
    check(OwnerPostHistory.mergeCurrent(pending,listOf(r),42)==listOf(pending,r))
    check(!OwnerPostRules.canStart(pending))
    check(OwnerPostRules.decode(OwnerPostRules.encode(pending))==pending)
    val many=List(50){r.copy(attempt=UUID.randomUUID())}
    check(OwnerPostHistory.mergeCurrent(pending,many,42).size==50)
    println("PASS: 8 pure Kotlin receipt/history scenarios")
}
