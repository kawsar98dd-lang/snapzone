package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.nativeautoposter.pro.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

/** Compiled only with the pinned official generated Java/JNI. No real UI is enabled in Batch 01. */
internal class TdlibSession(private val context: Context, private val publish: (AuthSnapshot) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val gate = AuthGate()
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var closeWatch: Runnable? = null
    private var logoutObserved = false
    private var closureKind = "NONE"
    private val vault = NativeVault(context)
    private var client: Client? = null
    private var nextResendAt = Long.MAX_VALUE
    private var canResend = false
    private var delivery = "UNKNOWN"
    private var epoch = 0L
    private fun checkThread() = check(Looper.myLooper() == Looper.getMainLooper())
    private fun emit() = publish(gate.state)
    private fun watchClosing() {
        if (gate.state.stage != AuthStage.CLOSING || closeWatch != null) return
        val current = epoch
        val watch = Runnable {
            closeWatch = null
            if (epoch == current) { gate.closeWaitExpired(); emit() }
        }
        closeWatch = watch
        main.postDelayed(watch, 60_000L)
    }
    fun start() {
        checkThread()
        // Explicit compile-time lock: enabling credentials requires a separately reviewed pilot commit.
        check(REAL_AUTH_ACCEPTED && context.packageName == "com.nativeautoposter.pro.pilot" && context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) { "PILOT_LOCKED" }
        check(client == null && owner == null)
        gate.reset(); logoutObserved = false; closureKind = "NONE"; emit()
        configureLogging()
        owner = this
        val current = ++epoch
        try { client = Client.create({ update -> main.post { if (epoch == current) onUpdate(update) } },
            { main.post { if (epoch == current) { gate.update(AuthStage.BLOCKED); emit() } } },
            { main.post { if (epoch == current) { gate.update(AuthStage.BLOCKED); emit() } } })
        } catch (e: Exception) { owner = null; gate.update(AuthStage.BLOCKED); emit(); throw e }
    }
    private fun onUpdate(value: TdApi.Object) {
        if (value !is TdApi.UpdateAuthorizationState) return
        val auth = value.authorizationState
        val stage = when(auth) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> AuthStage.PARAMETERS
            is TdApi.AuthorizationStateWaitPhoneNumber -> AuthStage.PHONE
            is TdApi.AuthorizationStateWaitCode -> {
                delivery = when(auth.codeInfo.type.javaClass.simpleName) {
                    "AuthenticationCodeTypeTelegramMessage" -> "TELEGRAM"
                    "AuthenticationCodeTypeSms" -> "SMS"
                    "AuthenticationCodeTypeCall", "AuthenticationCodeTypeFlashCall", "AuthenticationCodeTypeMissedCall" -> "CALL"
                    else -> "OTHER"
                }
                canResend = auth.codeInfo.nextType != null
                nextResendAt = android.os.SystemClock.elapsedRealtime() + auth.codeInfo.timeout.coerceAtLeast(0) * 1000L
                AuthStage.CODE
            }
            is TdApi.AuthorizationStateWaitPassword -> AuthStage.PASSWORD
            is TdApi.AuthorizationStateReady -> AuthStage.VERIFY_IDENTITY
            is TdApi.AuthorizationStateLoggingOut -> { logoutObserved = true; AuthStage.CLOSING }
            is TdApi.AuthorizationStateClosing -> AuthStage.CLOSING
            is TdApi.AuthorizationStateClosed -> AuthStage.CLOSED
            else -> AuthStage.BLOCKED // registration, premium, email, QR etc: no workaround
        }
        // A duplicate Ready update must not downgrade an already verified identity.
        if (stage == AuthStage.VERIFY_IDENTITY && gate.state.stage == AuthStage.READY) return
        gate.update(stage)
        if (stage == AuthStage.CLOSED) {
            closeWatch?.let { main.removeCallbacks(it) }; closeWatch = null
            closureKind = if (logoutObserved) "LOGOUT_STATE_AND_CLOSED" else "CLOSED_ONLY"
            client = null; epoch++; tasks.cancel(); if(owner === this) owner = null
        }
        watchClosing()
        emit()
        if (gate.state.stage == AuthStage.VERIFY_IDENTITY) request(AuthAction.IDENTITY, TdApi.GetMe())
    }
    suspend fun parameters(apiId: Int, apiHash: String) {
        checkThread(); require(apiId > 0 && apiHash.matches(Regex("[0-9a-fA-F]{32}")))
        if (gate.state.stage != AuthStage.PARAMETERS || gate.state.busy) return
        val current = epoch
        var temporary: ByteArray? = null
        try {
            val key = withContext(Dispatchers.IO) {
                val k = vault.databaseKey()
                temporary = k
                check(vault.database.isDirectory || vault.database.mkdirs())
                check(vault.files.isDirectory || vault.files.mkdirs())
                k
            }
            if (current != epoch || gate.state.stage != AuthStage.PARAMETERS || gate.state.busy) return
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
        } finally { temporary?.fill(0) }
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
    fun logout() { checkThread(); request(AuthAction.LOGOUT, TdApi.LogOut()) }
    fun closureStatus(): String = closureKind
    fun deliveryMethod(): String = delivery
    fun resendAvailable(): Boolean = canResend && android.os.SystemClock.elapsedRealtime() >= nextResendAt
    private fun request(action: AuthAction, function: TdApi.Function<*>): Boolean {
        checkThread()
        val active = client ?: return false
        if (action !in setOf(AuthAction.CLOSE,AuthAction.LOGOUT) && !REAL_AUTH_ACCEPTED) return false
        val ticket = gate.begin(action) ?: return false
        val current = epoch
        emit()
        val timeout = Runnable { if (epoch == current) { gate.timeout(ticket); emit() } }
        main.postDelayed(timeout, 45_000L)
        try {
            active.send(function) { value -> main.post {
                if (epoch != current || !gate.isPending(ticket)) { main.removeCallbacks(timeout); return@post }
                if (action == AuthAction.IDENTITY && value is TdApi.User) {
                    val id = value.id
                    tasks.launch {
                        try {
                            val bound = withContext(Dispatchers.IO) {
                                val existing = vault.boundId()
                                if (id > 0 && (existing == null || existing == id)) vault.bind(id)
                                existing
                            }
                            if (epoch == current && gate.isPending(ticket))
                                gate.complete(ticket, identity = id, boundIdentity = bound)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            if (epoch == current) gate.complete(ticket,error="STORAGE")
                        } finally {
                            main.removeCallbacks(timeout)
                            if (epoch == current) emit()
                        }
                    }
                    return@post
                }
                main.removeCallbacks(timeout)
                if (value is TdApi.Error) {
                    gate.complete(ticket, error = when (value.code) { 429 -> "RATE_LIMIT"; in 500..599 -> "NETWORK"; else -> "REJECTED" })
                } else if (action == AuthAction.IDENTITY) gate.complete(ticket, error = "NATIVE_ERROR")
                else gate.complete(ticket, error = if (value is TdApi.Ok) null else "NATIVE_ERROR")
                watchClosing()
                emit()
            } }
        } catch (_: Exception) { main.removeCallbacks(timeout); gate.complete(ticket, error = "NATIVE_ERROR"); emit() }
        return true
    }
    companion object {
        private var owner: TdlibSession? = null
        val REAL_AUTH_ACCEPTED: Boolean get() = BuildConfig.OWNER_LIVE_PILOT
        fun configureLogging() {
            check(Client.execute(TdApi.SetLogVerbosityLevel(0)) is TdApi.Ok) { "NATIVE_LOG_CONFIG" }
            check(Client.execute(TdApi.SetLogStream(TdApi.LogStreamEmpty())) is TdApi.Ok) { "NATIVE_LOG_CONFIG" }
        }
        fun smokeVersion(): String {
            configureLogging()
            val result = Client.execute(TdApi.GetOption("version"))
            check(result is TdApi.OptionValueString)
            return result.value
        }
    }
}
