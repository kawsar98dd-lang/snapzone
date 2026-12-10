package com.nativeautoposter.pro.nativeengine

/** No credential values or provider messages are retained in this model. */
enum class AuthStage { START, PARAMETERS, PHONE, CODE, PASSWORD, VERIFY_IDENTITY, READY, BLOCKED, CLOSING, CLOSED }
enum class AuthAction { PARAMETERS, PHONE, CODE, PASSWORD, RESEND, IDENTITY, CLOSE, LOGOUT }
data class AuthSnapshot(val stage: AuthStage = AuthStage.START, val busy: Boolean = false, val error: String? = null, val accountId: Long? = null)
data class Ticket(val generation: Long, val sequence: Long, val action: AuthAction)

/** Single-thread confined reducer; provider updates, not successful requests, drive authorization. */
class AuthGate {
    var state = AuthSnapshot(); private set
    private var generation = 0L
    private var sequence = 0L
    private var pending: Ticket? = null
    fun reset() { generation++; pending = null; state = AuthSnapshot() }
    fun update(stage: AuthStage) {
        if (state.stage == AuthStage.CLOSED || (state.stage == AuthStage.CLOSING && stage != AuthStage.CLOSED)) return
        if (pending?.action in setOf(AuthAction.CLOSE, AuthAction.LOGOUT) && stage !in setOf(AuthStage.CLOSING, AuthStage.CLOSED)) return
        if (state.stage == AuthStage.BLOCKED && stage !in setOf(AuthStage.CLOSING, AuthStage.CLOSED)) return
        if (stage == AuthStage.READY) return // only verified identity may set READY
        if (stage == state.stage) return
        pending = null
        state = AuthSnapshot(stage)
    }
    fun begin(action: AuthAction): Ticket? {
        if (pending != null && (action != AuthAction.CLOSE || pending?.action in setOf(AuthAction.CLOSE, AuthAction.LOGOUT))) return null
        val allowed = when (action) {
            AuthAction.PARAMETERS -> state.stage == AuthStage.PARAMETERS
            AuthAction.PHONE -> state.stage == AuthStage.PHONE
            AuthAction.CODE, AuthAction.RESEND -> state.stage == AuthStage.CODE
            AuthAction.PASSWORD -> state.stage == AuthStage.PASSWORD
            AuthAction.IDENTITY -> state.stage == AuthStage.VERIFY_IDENTITY
            AuthAction.CLOSE -> state.stage !in setOf(AuthStage.CLOSED, AuthStage.CLOSING)
            AuthAction.LOGOUT -> state.stage == AuthStage.READY || (state.stage == AuthStage.BLOCKED && state.error == "DUPLICATE_IDENTITY")
        }
        if (!allowed) return null
        return Ticket(generation, ++sequence, action).also { pending = it; state = state.copy(busy = true, error = null) }
    }
    fun isPending(ticket: Ticket): Boolean = pending == ticket
    fun complete(ticket: Ticket, error: String? = null, identity: Long? = null, boundIdentity: Long? = null): Boolean {
        if (pending != ticket) return false
        pending = null
        val safeError = error?.takeIf { it in setOf("REJECTED", "NETWORK", "TIMEOUT", "RATE_LIMIT", "STORAGE", "NATIVE_ERROR", "DUPLICATE_IDENTITY") } ?: if (error != null) "NATIVE_ERROR" else null
        state = when {
            safeError == "RATE_LIMIT" || (safeError != null && ticket.action in setOf(AuthAction.CLOSE, AuthAction.LOGOUT, AuthAction.IDENTITY)) -> AuthSnapshot(AuthStage.BLOCKED, error = safeError)
            safeError != null -> state.copy(busy = false, error = safeError)
            ticket.action == AuthAction.IDENTITY && identity != null && identity > 0 && (boundIdentity == null || boundIdentity == identity) -> AuthSnapshot(AuthStage.READY, accountId = identity)
            ticket.action == AuthAction.IDENTITY -> AuthSnapshot(AuthStage.BLOCKED, error = "IDENTITY_MISMATCH")
            ticket.action in setOf(AuthAction.CLOSE, AuthAction.LOGOUT) -> AuthSnapshot(AuthStage.CLOSING)
            else -> state.copy(busy = false)
        }
        return true
    }
    /** A provider may acknowledge Close/LogOut yet never report Closed.
     * Keep the session quarantined; only the provider Closed update releases ownership. */
    fun closeWaitExpired() {
        if (state.stage == AuthStage.CLOSING) {
            pending = null
            state = AuthSnapshot(AuthStage.BLOCKED, error = "TIMEOUT")
        }
    }
    fun timeout(ticket: Ticket) {
        if (pending != ticket) return
        pending = null
        // A lost response is ambiguous. Do not resubmit until a new provider state or explicit close.
        state = AuthSnapshot(AuthStage.BLOCKED, error = "TIMEOUT")
    }
}
