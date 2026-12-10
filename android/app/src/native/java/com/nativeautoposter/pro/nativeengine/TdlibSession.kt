package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

/** Compiled only with the pinned official generated Java/JNI. No real UI is enabled in Batch 01. */
internal class TdlibSession(private val context: Context, private val publish: (AuthSnapshot) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val gate = AuthGate()
    private val vault = NativeVault(context)
    private var client: Client? = null
    private var nextResendAt = Long.MAX_VALUE
    private var canResend = false
    private var epoch = 0L
    private fun checkThread() = check(Looper.myLooper() == Looper.getMainLooper())
    private fun emit() = publish(gate.state)
    fun start() {
        checkThread()
        // Explicit compile-time lock: enabling credentials requires a separately reviewed pilot commit.
        check(REAL_AUTH_ACCEPTED && context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) { "PILOT_LOCKED" }
        check(client == null)
        gate.reset(); emit()
        configureLogging()
        val current = ++epoch
        client = Client.create({ update -> main.post { if (epoch == current) onUpdate(update) } },
            { main.post { if (epoch == current) { gate.update(AuthStage.BLOCKED); emit() } } },
            { main.post { if (epoch == current) { gate.update(AuthStage.BLOCKED); emit() } } })
    }
    private fun onUpdate(value: TdApi.Object) {
        if (value !is TdApi.UpdateAuthorizationState) return
        val auth = value.authorizationState
        val stage = when(auth) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> AuthStage.PARAMETERS
            is TdApi.AuthorizationStateWaitPhoneNumber -> AuthStage.PHONE
            is TdApi.AuthorizationStateWaitCode -> {
                canResend = auth.codeInfo.nextType != null
                nextResendAt = android.os.SystemClock.elapsedRealtime() + auth.codeInfo.timeout.coerceAtLeast(0) * 1000L
                AuthStage.CODE
            }
            is TdApi.AuthorizationStateWaitPassword -> AuthStage.PASSWORD
            is TdApi.AuthorizationStateReady -> AuthStage.VERIFY_IDENTITY
            is TdApi.AuthorizationStateClosing, is TdApi.AuthorizationStateLoggingOut -> AuthStage.CLOSING
            is TdApi.AuthorizationStateClosed -> AuthStage.CLOSED
            else -> AuthStage.BLOCKED // registration, premium, email, QR etc: no workaround
        }
        // A duplicate Ready update must not downgrade an already verified identity.
        if (stage == AuthStage.VERIFY_IDENTITY && gate.state.stage == AuthStage.READY) return
        gate.update(stage); emit()
        if (stage == AuthStage.VERIFY_IDENTITY) request(AuthAction.IDENTITY, TdApi.GetMe())
        if (stage == AuthStage.CLOSED) { client = null; epoch++ }
    }
    fun parameters(apiId: Int, apiHash: String) {
        checkThread(); require(apiId > 0 && apiHash.matches(Regex("[0-9a-fA-F]{32}")))
        if (gate.state.stage != AuthStage.PARAMETERS || gate.state.busy) return
        val key = vault.databaseKey()
        try {
            check(vault.database.isDirectory || vault.database.mkdirs())
            check(vault.files.isDirectory || vault.files.mkdirs())
            val p = TdApi.SetTdlibParameters().apply {
                useTestDc = false
                databaseDirectory = vault.database.absolutePath
                filesDirectory = vault.files.absolutePath
                databaseEncryptionKey = key
                useFileDatabase = true
                useChatInfoDatabase = true
                useMessageDatabase = false
                useSecretChats = false
                this.apiId = apiId; this.apiHash = apiHash
                systemLanguageCode = "bn"
                deviceModel = "Android"
                systemVersion = Build.VERSION.RELEASE
                applicationVersion = "11.0.0"
            }
            request(AuthAction.PARAMETERS, p)
        } finally { key.fill(0) }
    }
    fun phone(number: String) { checkThread(); require(number.matches(Regex("\\+[1-9][0-9]{6,14}"))); request(AuthAction.PHONE, TdApi.SetAuthenticationPhoneNumber(number, null)) }
    fun code(value: String) { checkThread(); require(value.length in 1..32); request(AuthAction.CODE, TdApi.CheckAuthenticationCode(value)) }
    fun password(value: String) { checkThread(); require(value.isNotEmpty() && value.length <= 256); request(AuthAction.PASSWORD, TdApi.CheckAuthenticationPassword(value)) }
    fun resend() {
        checkThread()
        if (!canResend || android.os.SystemClock.elapsedRealtime() < nextResendAt) return
        if (request(AuthAction.RESEND, TdApi.ResendAuthenticationCode(null))) canResend = false
    }
    fun close() { checkThread(); request(AuthAction.CLOSE, TdApi.Close()) }
    private fun request(action: AuthAction, function: TdApi.Function<*>): Boolean {
        checkThread()
        val active = client ?: return false
        val ticket = gate.begin(action) ?: return false
        val current = epoch
        emit()
        val timeout = Runnable { if (epoch == current) { gate.timeout(ticket); emit() } }
        main.postDelayed(timeout, 45_000L)
        try {
            active.send(function) { value -> main.post {
                main.removeCallbacks(timeout)
                if (epoch != current || !gate.isPending(ticket)) return@post
                if (value is TdApi.Error) {
                    gate.complete(ticket, error = when (value.code) { 429 -> "RATE_LIMIT"; in 500..599 -> "NETWORK"; else -> "REJECTED" })
                } else if (action == AuthAction.IDENTITY && value is TdApi.User) {
                    try {
                        val bound = vault.boundId()
                        if (bound == null || bound == value.id) vault.bind(value.id)
                        gate.complete(ticket, identity = value.id, boundIdentity = bound)
                    } catch (_: Exception) { gate.complete(ticket, error = "STORAGE") }
                } else if (action == AuthAction.IDENTITY) gate.complete(ticket, error = "NATIVE_ERROR")
                else gate.complete(ticket, error = if (value is TdApi.Ok) null else "NATIVE_ERROR")
                emit()
            } }
        } catch (_: Exception) { main.removeCallbacks(timeout); gate.complete(ticket, error = "NATIVE_ERROR"); emit() }
        return true
    }
    companion object {
        const val REAL_AUTH_ACCEPTED = false
        fun configureLogging() {
            Client.execute(TdApi.SetLogVerbosityLevel(0))
            Client.execute(TdApi.SetLogStream(TdApi.LogStreamEmpty()))
        }
        fun smokeVersion(): String {
            configureLogging()
            val result = Client.execute(TdApi.GetOption("version"))
            check(result is TdApi.OptionValueString)
            return result.value
        }
    }
}
