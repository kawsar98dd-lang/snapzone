import com.nativeautoposter.pro.nativeengine.*
fun main() {
    val g = AuthGate()
    fun step(stage: AuthStage, action: AuthAction) { g.update(stage); val t = g.begin(action)!!; check(g.begin(action) == null); check(g.complete(t)); check(g.state.stage == stage) }
    step(AuthStage.PARAMETERS, AuthAction.PARAMETERS)
    step(AuthStage.PHONE, AuthAction.PHONE)
    step(AuthStage.CODE, AuthAction.CODE)
    step(AuthStage.PASSWORD, AuthAction.PASSWORD)
    g.update(AuthStage.VERIFY_IDENTITY); check(g.complete(g.begin(AuthAction.IDENTITY)!!, identity=42)); check(g.state.stage==AuthStage.READY && g.state.accountId==42L)
    g.reset(); g.update(AuthStage.CODE); val stale=g.begin(AuthAction.CODE)!!; g.update(AuthStage.PASSWORD); check(!g.complete(stale))
    val timed=g.begin(AuthAction.PASSWORD)!!; g.timeout(timed); check(g.state.stage==AuthStage.BLOCKED && !g.complete(timed) && g.begin(AuthAction.PASSWORD)==null)
    g.reset(); g.update(AuthStage.VERIFY_IDENTITY); g.complete(g.begin(AuthAction.IDENTITY)!!,identity=1,boundIdentity=2); check(g.state.stage==AuthStage.BLOCKED)
    g.reset(); g.update(AuthStage.CODE); g.complete(g.begin(AuthAction.CODE)!!,error="private"); check(g.state.error=="NATIVE_ERROR")
    g.complete(g.begin(AuthAction.CODE)!!,error="RATE_LIMIT"); check(g.state.stage==AuthStage.BLOCKED)
    g.reset(); g.update(AuthStage.PHONE); val old=g.begin(AuthAction.PHONE)!!; val close=g.begin(AuthAction.CLOSE)!!; check(!g.complete(old)); g.complete(close); g.update(AuthStage.CLOSED); g.update(AuthStage.PHONE); check(g.state.stage==AuthStage.CLOSED)
    println("PASS: pure Kotlin auth model, 10 scenarios (not Android or native login)")
}
