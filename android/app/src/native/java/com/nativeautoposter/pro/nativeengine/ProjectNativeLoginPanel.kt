package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nativeautoposter.pro.BuildConfig
import kotlinx.coroutines.*
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.util.UUID

/** Separate V2 private login-only acceptance. No chat listing or sending methods.
 * All callbacks serialized on main; native ownership retained until actual Closed.
 * The client-signed identity is not a remote Telegram attestation. */
private object ProjectNativeOwner {
    val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    val ownership=ProjectNativeOwnership()
    var loggedOutSlots by mutableStateOf<Set<UUID>>(emptySet());private set
    var session by mutableStateOf<ProjectNativeSession?>(null);private set
    fun start(context:Context,license:ProjectLicenseClient,slot:UUID){
        if(!projectNativeConfigured(context)||session!=null||!nativeCommercialIdle()||slot in loggedOutSlots)return
        val epoch=ProjectCandidateMode.captureForeground()?:return
        val token=ownership.acquire()?:return
        val next=ProjectNativeSession(context.applicationContext,license,slot,epoch,token)
        session=next;next.start()
    }
    fun stop(){session?.stop()}
    fun recordLogout(slot:UUID){loggedOutSlots=loggedOutSlots+slot}
    fun released(s:ProjectNativeSession,token:Long,closed:Boolean,neverCreated:Boolean){
        if(session===s&&ownership.release(token,closed,neverCreated))session=null
    }
}
private fun projectNativeConfigured(c:Context)=BuildConfig.PROJECT_NATIVE_ACCEPTANCE&&BuildConfig.PROJECT_LICENSE_V2&&
    BuildConfig.CUSTOMER_PRIVATE_LOGIN&&CommercialCandidateConfig.isCandidate(c)&&
    BuildConfig.CUSTOMER_TELEGRAM_API_ID>0&&BuildConfig.CUSTOMER_TELEGRAM_API_HASH.matches(Regex("[0-9a-fA-F]{32}"))

private class ProjectNativeSession(private val context:Context,private val license:ProjectLicenseClient,
    val slot:UUID,private val epoch:Long,private val token:Long){
    private val main=Handler(Looper.getMainLooper())
    private val gate=AuthGate()
    private val logoutEvidence=ProjectLogoutEvidence()
    var state by mutableStateOf(AuthSnapshot());private set
    private var client:Client?=null
    private var vault:NativeVault?=null
    private var creationAttempted=false
    private var closing=false
    private var closed=false
    private var parametersStarted=false
    private var pendingTimeout:Job?=null
    private var heartbeat:Job?=null
    private var ioCount=0
    private var closeSeen=false
    private var closeDeadline:Job?=null
    private fun emit(){state=gate.state}
    private fun live()=!closing&&!closed&&ProjectNativeOwner.ownership.active(token)&&ProjectCandidateMode.validForeground(epoch)
    private fun work(block:suspend ()->Unit){
        ioCount++
        ProjectNativeOwner.jobs.launch {
            try{block()}catch(_:Exception){stop()}finally{ioCount--;releaseIfSafe()}
        }
    }
    private fun releaseIfSafe(){
        if(ioCount==0&&(closeSeen||closing&&!creationAttempted)){
            closed=true;closeDeadline?.cancel();if(logoutEvidence.confirmed())ProjectNativeOwner.recordLogout(slot);ProjectNativeOwner.released(this,token,closeSeen,!creationAttempted)
        }
    }
    fun start(){
        work {
            val v=withContext(Dispatchers.IO){license.admitNativeSlot(slot)}
            if(v==null||!live()){stop();return@work}
            vault=v;creationAttempted=true
            try{
                TdlibSession.configureLogging()
                client=Client.create({u->if(u is TdApi.UpdateAuthorizationState)main.post{update(u.authorizationState)}},
                    {main.post{stop()}},{main.post{stop()}})
            }catch(_:Exception){stop();return@work}
            heartbeat=ProjectNativeOwner.jobs.launch{
                while(live()){
                    delay(45_000)
                    if(!live())break
                    if(state.busy)continue
                    val id=state.accountId
                    ioCount++
                    try{
                        val ok=withContext(Dispatchers.IO){if(id==null)license.admitNativeSlot(slot)!=null else license.checkNativeIdentity(slot,id)}
                        if(!ok||!live()){stop();break}
                    }finally{ioCount--;releaseIfSafe()}
                }
            }
        }
    }
    private fun update(a:TdApi.AuthorizationState){
        if(a is TdApi.AuthorizationStateClosed){
            logoutEvidence.closed();closeSeen=true;closing=true;closed=true;client=null;heartbeat?.cancel();pendingTimeout?.cancel()
            ProjectNativeOwner.ownership.stop(token);gate.update(AuthStage.CLOSED);emit();releaseIfSafe();return
        }
        if(a is TdApi.AuthorizationStateLoggingOut){logoutEvidence.loggingOut();stop(false);return}
        if(a is TdApi.AuthorizationStateClosing){stop(false);return}
        if(!live()){stop();return}
        val stage=when(a){
            is TdApi.AuthorizationStateWaitTdlibParameters->AuthStage.PARAMETERS
            is TdApi.AuthorizationStateWaitPhoneNumber->AuthStage.PHONE
            is TdApi.AuthorizationStateWaitCode->AuthStage.CODE
            is TdApi.AuthorizationStateWaitPassword->AuthStage.PASSWORD
            is TdApi.AuthorizationStateReady->AuthStage.VERIFY_IDENTITY
            else->AuthStage.BLOCKED
        }
        if(stage==AuthStage.VERIFY_IDENTITY&&state.stage==AuthStage.READY)return
        gate.update(stage);emit()
        when(stage){
            AuthStage.PARAMETERS->if(!parametersStarted){parametersStarted=true;parameters()}
            AuthStage.VERIFY_IDENTITY->request(AuthAction.IDENTITY,TdApi.GetMe())
            AuthStage.BLOCKED->stop()
            else->Unit
        }
    }
    private fun parameters(){
        work{
            val v=checkNotNull(vault)
            val key=withContext(Dispatchers.IO){
                v.databaseKey().also{k->
                    try{check(v.database.isDirectory||v.database.mkdirs());check(v.files.isDirectory||v.files.mkdirs())}
                    catch(e:Exception){k.fill(0);throw e}
                }
            }
            try{
                if(!live()){stop();return@work}
                val p=TdApi.SetTdlibParameters().apply{
                    useTestDc=false;databaseDirectory=v.database.absolutePath;filesDirectory=v.files.absolutePath
                    databaseEncryptionKey=key;useFileDatabase=true;useChatInfoDatabase=true
                    useMessageDatabase=false;useSecretChats=false;apiId=BuildConfig.CUSTOMER_TELEGRAM_API_ID;apiHash=BuildConfig.CUSTOMER_TELEGRAM_API_HASH
                    systemLanguageCode="en";deviceModel="Android";systemVersion=android.os.Build.VERSION.RELEASE;applicationVersion=BuildConfig.VERSION_NAME
                }
                // Await dispatch before wiping the encryption key.
                requestChecked(AuthAction.PARAMETERS,p)
            }finally{key.fill(0)}
        }
    }
    fun submit(value:String){
        when(state.stage){
            AuthStage.PHONE->if(value.matches(Regex("\\+[1-9][0-9]{6,14}")))request(AuthAction.PHONE,TdApi.SetAuthenticationPhoneNumber(value,null))
            AuthStage.CODE->if(value.length in 1..32)request(AuthAction.CODE,TdApi.CheckAuthenticationCode(value))
            AuthStage.PASSWORD->if(value.length in 1..256)request(AuthAction.PASSWORD,TdApi.CheckAuthenticationPassword(value))
            else->Unit
        }
    }
    private fun request(action:AuthAction,function:TdApi.Function<*>){work{requestChecked(action,function)}}
    private suspend fun requestChecked(action:AuthAction,function:TdApi.Function<*>){
        if(!live()){stop();return}
        val ticket=gate.begin(action)?:return
        emit()
        val admitted=withContext(Dispatchers.IO){license.admitNativeSlot(slot)!=null}
        if(!admitted||!live()||!gate.isPending(ticket)){stop();return}
        val active=client?:run{stop();return}
        pendingTimeout?.cancel()
        pendingTimeout=ProjectNativeOwner.jobs.launch{
            delay(45_000)
            if(gate.isPending(ticket)){gate.timeout(ticket);emit();stop()}
        }
        try{active.send(function){result->ProjectNativeOwner.jobs.launch{
            if(!live()||!gate.isPending(ticket))return@launch
            if(action==AuthAction.IDENTITY){
                val id=(result as? TdApi.User)?.id
                if(id==null||id<=0){gate.complete(ticket,error="NATIVE_ERROR");emit();stop();return@launch}
                work{
                    val ok=withContext(Dispatchers.IO){license.bindNativeIdentity(slot,id)}
                    if(!ok||!live()||!gate.isPending(ticket)){stop();return@work}
                    gate.complete(ticket,identity=id);pendingTimeout?.cancel();emit()
                }
                return@launch
            }
            pendingTimeout?.cancel()
            val error=if(result is TdApi.Error)if(result.code==429)"RATE_LIMIT" else "REJECTED" else if(result is TdApi.Ok)null else "NATIVE_ERROR"
            gate.complete(ticket,error=error);emit()
            if(error=="RATE_LIMIT"||action==AuthAction.PARAMETERS&&error!=null)stop()
        }}}catch(_:Exception){stop()}
    }
    fun logout(){
        if(!live()||state.stage!=AuthStage.READY||state.busy)return
        val active=client?:return
        val ticket=gate.begin(AuthAction.LOGOUT)?:return
        logoutEvidence.request();emit();heartbeat?.cancel()
        pendingTimeout?.cancel()
        pendingTimeout=ProjectNativeOwner.jobs.launch{delay(45_000);logoutEvidence.invalidate();if(!closeSeen)stop()}
        try{active.send(TdApi.LogOut()){r->main.post{
            logoutEvidence.acknowledge(r is TdApi.Ok)
            if(r is TdApi.Ok)stop(false) else {logoutEvidence.invalidate();stop()}
        }}}catch(_:Exception){logoutEvidence.invalidate();stop()}
    }
    // Closing is permitted even if the license has been revoked. Never release a server slot here.
    fun stop(sendClose:Boolean=true){
        if(closed||closing)return
        closing=true;ProjectNativeOwner.ownership.stop(token);heartbeat?.cancel();pendingTimeout?.cancel()
        gate.update(AuthStage.CLOSING);emit()
        if(!creationAttempted){releaseIfSafe();return}
        closeDeadline=ProjectNativeOwner.jobs.launch{delay(60_000);if(!closeSeen){gate.closeWaitExpired();emit()}}
        if(sendClose)try{client?.send(TdApi.Close()){} }catch(_:Exception){gate.closeWaitExpired();emit()}
    }
}
internal fun projectNativeIdle()=ProjectNativeOwner.session==null&&ProjectNativeOwner.ownership.idle()
internal fun projectNativeStop()=ProjectNativeOwner.stop()
internal fun projectNativeLogoutConfirmed(slot:UUID)=slot in ProjectNativeOwner.loggedOutSlots
@Composable internal fun ProjectNativeLoginPanel(bn:Boolean,license:ProjectLicenseClient,slots:List<String>,enabled:Boolean){
    val c=LocalContext.current
    if(!projectNativeConfigured(c))return
    val session=ProjectNativeOwner.session
    fun tr(a:String,b:String)=if(bn)a else b
    Text(tr("Native লগইন পরীক্ষা","Native login acceptance"),style=MaterialTheme.typography.titleMedium)
    if(session==null){
        for(slot in slots.filterNot{projectNativeLogoutConfirmed(UUID.fromString(it))})OutlinedButton(enabled=enabled&&projectNativeIdle(),onClick={ProjectNativeOwner.start(c,license,UUID.fromString(slot))}){Text(tr("সংযোগ করুন","Connect")+" · "+slot.take(8))}
    }else{
        val s=session.state
        var input by remember(session,s.stage,ProjectCandidateMode.foreground){mutableStateOf("")}
        Text(s.stage.name)
        if(s.stage in setOf(AuthStage.PHONE,AuthStage.CODE,AuthStage.PASSWORD)){
            OutlinedTextField(input,{input=it.take(256)},singleLine=true,visualTransformation=PasswordVisualTransformation(),enabled=ProjectCandidateMode.foreground&&!s.busy,label={Text(tr("লগইন তথ্য","Login input"))})
            Button(enabled=ProjectCandidateMode.foreground&&!s.busy&&input.isNotEmpty(),onClick={val value=input;input="";session.submit(value)}){Text(tr("যাচাই","Verify"))}
        }
        if(s.stage==AuthStage.READY){
            Text(tr("পরিচয় যাচাই হয়েছে। পোস্টিং বন্ধ।","Identity verified. Posting locked."))
            var confirmLogout by remember(session){mutableStateOf(false)}
            OutlinedButton(enabled=!s.busy&&ProjectCandidateMode.foreground,onClick={confirmLogout=true}){Text(tr("Telegram লগআউট","Log out of Telegram"))}
            if(confirmLogout)AlertDialog(onDismissRequest={confirmLogout=false},title={Text(tr("লগআউট করবেন?","Log out?"))},text={Text(tr("স্লট স্বয়ংক্রিয়ভাবে মুক্ত হবে না।","The slot will not be automatically released."))},confirmButton={TextButton(onClick={confirmLogout=false;session.logout()}){Text(tr("লগআউট","Log out"))}},dismissButton={TextButton(onClick={confirmLogout=false}){Text(tr("বাতিল","Cancel"))}})
        }
        OutlinedButton(onClick={input="";session.stop()}){Text(tr("সংযোগ বন্ধ","Disconnect"))}
        if(s.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
