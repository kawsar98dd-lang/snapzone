package com.nativeautoposter.pro.nativeengine

import java.util.UUID

/** Single-client admission reducer. No provider calls or credentials.
 * Only a trusted adapter may acknowledge closure. Timeout quarantines the client.
 */
internal enum class SessionPhase { OPENING, ACTIVE, CLOSING, QUARANTINED }
internal data class SessionTicket(val scope: AccountScope, val generation: UUID)
internal data class SessionStatus(val ticket: SessionTicket, val phase: SessionPhase)
internal class SessionLifecycle {
    private var current: SessionStatus? = null
    @Synchronized fun snapshot(): SessionStatus? = current
    @Synchronized fun requestOpen(scope: AccountScope, admitted: Boolean): SessionTicket? {
        if (!admitted || current != null) return null
        return SessionTicket(scope,UUID.randomUUID()).also { current = SessionStatus(it,SessionPhase.OPENING) }
    }
    @Synchronized fun identityReady(ticket: SessionTicket, admitted: Boolean): Boolean {
        if (current != SessionStatus(ticket,SessionPhase.OPENING)) return false
        current = SessionStatus(ticket,if(admitted) SessionPhase.ACTIVE else SessionPhase.CLOSING)
        return admitted
    }
    @Synchronized fun requestClose(ticket: SessionTicket): Boolean {
        val state = current ?: return false
        if (state.ticket != ticket || state.phase == SessionPhase.CLOSING) return false
        current = state.copy(phase=SessionPhase.CLOSING)
        return true
    }
    @Synchronized fun timeout(ticket: SessionTicket): Boolean {
        val state = current ?: return false
        if (state.ticket != ticket) return false
        current = state.copy(phase=SessionPhase.QUARANTINED)
        return true
    }
    @Synchronized fun providerClosed(ticket: SessionTicket): Boolean {
        if (current?.ticket != ticket) return false
        current = null
        return true
    }
    @Synchronized fun permits(ticket: SessionTicket, admitted: Boolean): Boolean =
        admitted && current == SessionStatus(ticket,SessionPhase.ACTIVE)
}
