package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

/** Login-only commercial adapter. One native client per process, quarantine on
 * ambiguous creation/closure. Only direct explicit user authentication.
 * No owner catalog, message sending, chat discovery, auto resend, or background login. */
private class CommercialNativeSession(
    private val context:Context,val scope:AccountScope,private val config:SavedApiConfig,
    private val publish:(AuthSnapshot)->Unit,private val released:()->Unit
){
    private val main=Handler(Looper.getMainLooper())
    private val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val gate=AuthGate()
    private val vault=NativeVault(context,scope)
    private var client:Client?=null
    private var stopping=false
    private var closed=false
    private var parameterStarted=false
    private var closeTimer:Runnable?=null
    private var expiryTimer:Runnable?=null
    private var pauseTimer:Runnable?=null
    private var pauseDeadline:Long?=null
    private fun clearPause(){
        pauseTimer?.let{main.removeCallbacks(it)}
        pauseTimer=null;pauseDeadline=null
    }
    /** Called immediately before foreground authorization is withdrawn. */
    fun pauseForCode():Boolean {
        if(!allowed()||client==null||pauseDeadline!=null)return false
        val now=android.os.SystemClock.elapsedRealtime()
        val deadline=CommercialAuthPauseRules.deadline(gate.state.stage,gate.state.busy,ioInFlight,
            now,CustomerLicenseOwner.remainingMillis(scope))?:return false
        pauseDeadline=deadline
        val timer=Runnable{close()};pauseTimer=timer
        main.postDelayed(timer,(deadline-now).coerceAtLeast(0L))
        return true
    }
    fun resumePaused():Boolean {
        val ok=CommercialAuthPauseRules.canResume(pauseDeadline,android.os.SystemClock.elapsedRealtime(),allowed())
        clearPause()
        if(!ok)close()
        return ok
    }
    private var ioInFlight=0
    private var releasedOnce=false
    private fun releaseIfFinished(){
        if(!closed||ioInFlight!=0||releasedOnce)return
        releasedOnce=true
        CustomerLicenseOwner.disconnected(scope)
        released()
        jobs.cancel()
    }
    private fun trackIo(block:suspend ()->Unit){
        ioInFlight++
        jobs.launch {
            try{block()}finally{ioInFlight--;releaseIfFinished()}
        }
    }
    private fun allowed()=!closed&&!stopping&&CustomerLicenseOwner.allows(scope)
    private fun emit()=publish(gate.state)
    fun start(){
        if(CommercialCandidateConfig.appConfig(context)==null||!allowed()){closed=true;releaseIfFinished();return}
        gate.reset();emit()
        val remaining=CustomerLicenseOwner.remainingMillis(scope)
        if(remaining<=0){closed=true;releaseIfFinished();return}
        val expiry=Runnable{close()};expiryTimer=expiry;main.postDelayed(expiry,remaining)
        try{
            TdlibSession.configureLogging()
            client=Client.create({u->main.post{if(!closed)update(u)}},
                {main.post{if(!closed)close()}},{main.post{if(!closed)close()}})
        }catch(_:Exception){
            // Do not release the process owner on ambiguous Client.create failure.
            stopping=true;expiryTimer?.let{main.removeCallbacks(it)};gate.update(AuthStage.BLOCKED);emit()
        }
    }
    private fun update(value:TdApi.Object){
        if(value !is TdApi.UpdateAuthorizationState)return
        val stage=when(value.authorizationState){
            is TdApi.AuthorizationStateWaitTdlibParameters->AuthStage.PARAMETERS
            is TdApi.AuthorizationStateWaitPhoneNumber->AuthStage.PHONE
            is TdApi.AuthorizationStateWaitCode->AuthStage.CODE
            is TdApi.AuthorizationStateWaitPassword->AuthStage.PASSWORD
            is TdApi.AuthorizationStateReady->AuthStage.VERIFY_IDENTITY
            is TdApi.AuthorizationStateLoggingOut,is TdApi.AuthorizationStateClosing->AuthStage.CLOSING
            is TdApi.AuthorizationStateClosed->AuthStage.CLOSED
            else->AuthStage.BLOCKED
        }
        if(stage==AuthStage.CLOSED){
            closed=true;stopping=true;client=null;closeTimer?.let{main.removeCallbacks(it)}
            expiryTimer?.let{main.removeCallbacks(it)};clearPause()
            gate.update(AuthStage.CLOSED);CustomerLicenseOwner.disconnected(scope);emit();releaseIfFinished();return
        }
        if(stopping){if(stage==AuthStage.CLOSING){gate.update(stage);emit()};return}
        if(pauseDeadline!=null){
            // While paused only an unchanged waiting-state notification is tolerated.
            // Any transition requires explicit foreground reconnection, not background authentication.
            if(stage!=gate.state.stage||android.os.SystemClock.elapsedRealtime()>=checkNotNull(pauseDeadline))close()
            return
        }
        if(!allowed()){close();return}
        if(stage==AuthStage.VERIFY_IDENTITY&&gate.state.stage==AuthStage.READY)return
        gate.update(stage);emit()
        when(stage){
            AuthStage.PARAMETERS->if(!parameterStarted){parameterStarted=true;parameters()}
            AuthStage.VERIFY_IDENTITY->request(AuthAction.IDENTITY,TdApi.GetMe())
            AuthStage.BLOCKED->close()
            else->Unit
        }
    }
    private fun parameters(){
        trackIo {
            var key:ByteArray?=null
            try{
                withContext(Dispatchers.IO){
                    val k=vault.databaseKey();key=k
                    try{
                        check(vault.database.isDirectory||vault.database.mkdirs())
                        check(vault.files.isDirectory||vault.files.mkdirs())
                        k
                    }catch(e:Exception){k.fill(0);throw e}
                }
                if(!allowed()){close();return@trackIo}
                val p=TdApi.SetTdlibParameters().apply {
                    useTestDc=false;databaseDirectory=vault.database.absolutePath;filesDirectory=vault.files.absolutePath
                    databaseEncryptionKey=checkNotNull(key);useFileDatabase=true;useChatInfoDatabase=true
                    useMessageDatabase=false;useSecretChats=false;apiId=config.apiId;apiHash=config.apiHash
                    systemLanguageCode="bn";deviceModel="Android";systemVersion=android.os.Build.VERSION.RELEASE
                    applicationVersion="11.2.1"
                }
                request(AuthAction.PARAMETERS,p)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){close()}
            finally{key?.fill(0)}
        }
    }
    fun phone(v:String){if(v.matches(Regex("\\+[1-9][0-9]{6,14}")))request(AuthAction.PHONE,TdApi.SetAuthenticationPhoneNumber(v,null))}
    fun code(v:String){if(v.length in 1..32)request(AuthAction.CODE,TdApi.CheckAuthenticationCode(v))}
    fun password(v:String){if(v.length in 1..256)request(AuthAction.PASSWORD,TdApi.CheckAuthenticationPassword(v))}
    private fun request(action:AuthAction,function:TdApi.Function<*>){
        if(!allowed()){close();return}
        val active=client?:return
        val ticket=gate.begin(action)?:return
        emit()
        val timeout=Runnable{if(!closed&&gate.isPending(ticket)){gate.timeout(ticket);emit();close()}}
        main.postDelayed(timeout,45_000L)
        try{
            active.send(function){result->main.post{
                if(closed||stopping||!gate.isPending(ticket)){main.removeCallbacks(timeout);return@post}
                if(!allowed()){main.removeCallbacks(timeout);close();return@post}
                if(action==AuthAction.IDENTITY&&result is TdApi.User){
                    val id=result.id
                    trackIo {
                        try{
                            val verified=CustomerLicenseOwner.verifyNativeIdentity(scope,id)
                            if(!stopping&&allowed()&&gate.isPending(ticket)){
                                if(verified)gate.complete(ticket,identity=id)
                                else gate.complete(ticket,error="STORAGE")
                                emit()
                                if(!verified)close()
                            }else {CustomerLicenseOwner.disconnected(scope);close()}
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){close()}
                        finally{main.removeCallbacks(timeout)}
                    }
                    return@post
                }
                main.removeCallbacks(timeout)
                val error=if(result is TdApi.Error){
                    when(result.code){429->"RATE_LIMIT";in 500..599->"NETWORK";else->"REJECTED"}
                }else if(result is TdApi.Ok&&action!=AuthAction.IDENTITY)null else "NATIVE_ERROR"
                gate.complete(ticket,error=error);emit()
                if(action==AuthAction.IDENTITY||action==AuthAction.PARAMETERS&&error!=null||error=="RATE_LIMIT")close()
            }}
        }catch(_:Exception){main.removeCallbacks(timeout);gate.complete(ticket,error="NATIVE_ERROR");emit();close()}
    }
    fun close(){
        if(closed||stopping)return
        stopping=true
        clearPause()
        expiryTimer?.let{main.removeCallbacks(it)}
        CustomerLicenseOwner.disconnected(scope)
        gate.update(AuthStage.BLOCKED);emit()
        val active=client?:return
        gate.update(AuthStage.CLOSING);emit()
        val timer=Runnable{if(!closed){gate.closeWaitExpired();emit()}}
        closeTimer=timer;main.postDelayed(timer,60_000L)
        try{active.send(TdApi.Close()){ /* Only provider Closed releases ownership. */ }}
        catch(_:Exception){gate.closeWaitExpired();emit()}
    }
}
private object CommercialNativeOwner{
    var state by mutableStateOf(AuthSnapshot());private set
    var session by mutableStateOf<CommercialNativeSession?>(null);private set
    fun start(context:Context,scope:AccountScope){
        if(session!=null||!CustomerLicenseOwner.allows(scope))return
        val config=CommercialCandidateConfig.appConfig(context)?:return
        val next=CommercialNativeSession(context.applicationContext,scope,config,{state=it},{session=null})
        session=next
        next.start()
    }
    fun close(){session?.close()}
}
internal fun nativeCommercialStop(){CommercialNativeOwner.close()}
internal fun nativeCommercialPauseForCode():Boolean=CommercialNativeOwner.session?.pauseForCode()==true
internal fun nativeCommercialResumePaused():Boolean=CommercialNativeOwner.session?.resumePaused()==true
@Composable internal fun CommercialNativeLoginPanel(bn:Boolean){
    val context=LocalContext.current
    val tr:(String,String)->String={b,e->if(bn)b else e}
    val state=CommercialNativeOwner.state
    val session=CommercialNativeOwner.session
    val slots=CustomerLicenseOwner.slots
    val configured=CommercialCandidateConfig.appConfig(context)!=null
    var selected by remember{mutableStateOf<AccountScope?>(null)}
    var expanded by remember{mutableStateOf(false)}
    var input by remember(state.stage,session,CustomerLicenseOwner.isForeground){mutableStateOf("")}
    val enabled=CustomerLicenseOwner.isForeground&&!state.busy&&!CustomerLicenseOwner.busy
    Text(tr("Telegram অ্যাকাউন্ট","Telegram account"),style=MaterialTheme.typography.titleLarge)
    if(!configured){Text(tr("অ্যাপের নিজস্ব Telegram API configuration ও release অনুমোদন এখনো বাকি।","Registered app API configuration and release approval are pending."));return}
    // A snapshot is display-only; every start/action rechecks live monotonic lease.
    if(session==null){
        val index=slots.indexOfFirst{it.scope==selected}
        Box {
            OutlinedButton(enabled=enabled&&slots.isNotEmpty(),onClick={expanded=true},modifier=Modifier.fillMaxWidth()){
                Text(if(index>=0)tr("স্লট ","Slot ")+(index+1) else tr("স্লট নির্বাচন","Select slot"))
            }
            DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){
                slots.forEachIndexed{i,slot->
                    DropdownMenuItem(text={Text(tr("স্লট ","Slot ")+(i+1)+if(slot.providerId!=null)tr(" · আগে যাচাইকৃত"," · Previously verified")else tr(" · খালি"," · Empty"))},
                        onClick={selected=slot.scope;expanded=false})
                }
            }
        }
        Button(enabled=enabled&&index>=0,onClick={selected?.let{CommercialNativeOwner.start(context,it)}},modifier=Modifier.fillMaxWidth()){
            Text(tr("বাস্তব সংযোগ শুরু","Start real connection"))
        }
        return
    }
    // Recheck when the foreground lease status is refreshed. Network or app stop also closes.
    // No commercial provider operations are enabled by this audit.
    LaunchedEffect(session,CustomerLicenseOwner.status,CustomerLicenseOwner.busy){
        if(CustomerLicenseOwner.isForeground&&!CustomerLicenseOwner.allows(session.scope))CommercialNativeOwner.close()
    }
    val stageLabel=when(state.stage){
        AuthStage.START->tr("সংযোগ শুরু হচ্ছে","Connecting")
        AuthStage.PARAMETERS->tr("অ্যাপ পরিচয় যাচাই","Checking app configuration")
        AuthStage.PHONE->tr("ফোন নম্বর যাচাই","Phone verification")
        AuthStage.CODE->tr("OTP প্রয়োজন","OTP required")
        AuthStage.PASSWORD->tr("2FA প্রয়োজন","2FA required")
        AuthStage.VERIFY_IDENTITY->tr("অ্যাকাউন্ট পরিচয় যাচাই","Verifying account identity")
        AuthStage.READY->tr("অ্যাকাউন্ট সংযুক্ত","Account connected")
        AuthStage.BLOCKED->tr("সংযোগ আটকে আছে","Connection blocked")
        AuthStage.CLOSING->tr("সংযোগ বন্ধ হচ্ছে","Closing connection")
        AuthStage.CLOSED->tr("সংযোগ বন্ধ","Disconnected")
    }
    Text(stageLabel,style=MaterialTheme.typography.titleMedium)
    if(state.stage==AuthStage.CODE||state.stage==AuthStage.PASSWORD)
        Text(tr("কোড দেখতে অন্য অ্যাপে গেলে সর্বোচ্চ ৯০ সেকেন্ডের বিরতি পাওয়া যেতে পারে। ফিরে এসে নিজে যাচাই করুন।","You may switch apps to read your code for up to 90 seconds. Return and verify it yourself."),style=MaterialTheme.typography.bodySmall)
    when(state.stage){
        AuthStage.PHONE,AuthStage.CODE,AuthStage.PASSWORD->{
            val phone=state.stage==AuthStage.PHONE
            val label=when(state.stage){AuthStage.PHONE->tr("ফোন নম্বর (+ সহ)","Phone number (+ prefix)");AuthStage.CODE->"OTP";else->"2FA"}
            OutlinedTextField(input,{input=it.take(if(phone)16 else if(state.stage==AuthStage.CODE)32 else 256)},
                label={Text(label)},singleLine=true,enabled=enabled,
                visualTransformation=if(phone)androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions=KeyboardOptions(keyboardType=if(phone)KeyboardType.Phone else KeyboardType.Password),modifier=Modifier.fillMaxWidth())
            Button(enabled=enabled&&input.isNotBlank(),onClick={
                val v=input;input=""
                when(state.stage){AuthStage.PHONE->session.phone(v);AuthStage.CODE->session.code(v);AuthStage.PASSWORD->session.password(v);else->Unit}
            },modifier=Modifier.fillMaxWidth()){Text(tr("যাচাই করুন","Verify"))}
        }
        AuthStage.READY->Text(tr("Telegram পরিচয় যাচাই হয়েছে। পোস্টিং এখনো বন্ধ।","Telegram identity verified. Posting remains locked."))
        AuthStage.BLOCKED->Text(tr("সংযোগ বন্ধ বা অনিশ্চিত। প্রয়োজনে অ্যাপ প্রক্রিয়া পুনরায় শুরু করুন।","Connection blocked or uncertain. Restart the app process if necessary."),color=MaterialTheme.colorScheme.error)
        else->Unit
    }
    state.error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    OutlinedButton(onClick={input="";CommercialNativeOwner.close()},modifier=Modifier.fillMaxWidth()){
        Text(tr("সংযোগ বন্ধ করুন (লগআউট নয়)","Close connection (not logout)"))
    }
}
