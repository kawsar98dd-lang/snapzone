package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nativeautoposter.pro.BuildConfig
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** A different project build may update the same package; never silently switch identities.
 * This is license-only staging; no Telegram login or native dispatch path is enabled. */
internal object ProjectCandidateMode {
    private val foregroundGate=ProjectForegroundGate()
    var foreground by mutableStateOf(false);private set
    fun foregroundChanged(value:Boolean){foregroundGate.setForeground(value);foreground=value;if(!value)projectNativeStop()}
    fun captureForeground():Long?=foregroundGate.capture()
    fun validForeground(epoch:Long)=foregroundGate.valid(epoch)
    private fun marker(c:Context)=File(c.noBackupFilesDir,"tgp2-project-pin")
    fun selected(c:Context)=BuildConfig.PROJECT_LICENSE_V2||marker(c).exists()||File(c.noBackupFilesDir,"tgp2-project-pin.bak").exists()
    @Synchronized fun create(c:Context):ProjectLicenseClient{
        check(BuildConfig.PROJECT_LICENSE_V2&&CommercialCandidateConfig.isCandidate(c))
        val project=BuildConfig.TGP_PROJECT_ID
        check(ProjectLicenseProtocol.validProject(project))
        val client=ProjectLicenseClient(c,project,BuildConfig.TGP_LICENSE_ORIGIN,mapOf(BuildConfig.TGP_LICENSE_KID to ProjectLicenseProtocol.decode(BuildConfig.TGP_LICENSE_SPKI,256)),foregroundGate)
        val pin=AtomicFile(marker(c))
        if(marker(c).exists()||File(c.noBackupFilesDir,"tgp2-project-pin.bak").exists()){
            val old=pin.openRead().use{input->val out=java.io.ByteArrayOutputStream();while(out.size()<65){val b=input.read();if(b<0)break;out.write(b)};out.toByteArray()}
            check(old.contentEquals(project.toByteArray(Charsets.US_ASCII))){"PROJECT_SWITCH_BLOCKED"}
        }else{
            check(!File(c.noBackupFilesDir,"commercial-enrollment-v1").exists()){"LEGACY_MIGRATION_REQUIRED"}
            val stream=pin.startWrite()
            try{stream.write(project.toByteArray(Charsets.US_ASCII));stream.fd.sync();pin.finishWrite(stream)}catch(e:Exception){pin.failWrite(stream);throw e}
        }
        return client
    }
}
@Composable internal fun ProjectActivationPanel(bn:Boolean){
    val context=LocalContext.current.applicationContext
    fun tr(a:String,b:String)=if(bn)a else b
    val scope=rememberCoroutineScope()
    var client by remember { mutableStateOf<ProjectLicenseClient?>(null) }
    var phase by remember { mutableStateOf<EnrollmentPhase?>(null) }
    var lease by remember { mutableStateOf<ProjectLease?>(null) }
    var slots by remember { mutableStateOf<List<Pair<String,String>>>(emptyList()) }
    var used by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var code by remember(ProjectCandidateMode.foreground){mutableStateOf("")}
    var pendingSlot by remember { mutableStateOf<String?>(null) }
    var lastNetwork by remember { mutableLongStateOf(0L) }
    val foreground=ProjectCandidateMode.foreground
    suspend fun readSlots(c:ProjectLicenseClient){
        val response=withContext(Dispatchers.IO){c.slotAction("list","-")}
        val a=response.getJSONArray("slots")
        val count=response.getInt("used")
        check(count in 0..30&&a.length()==count)
        slots=(0 until a.length()).map{val row=a.getJSONObject(it);row.getString("slot_id") to row.getString("state")}
        used=count
        pendingSlot=null
    }
    fun action(run:suspend (ProjectLicenseClient)->Unit){
        val c=client?:return
        if(busy||!foreground||!projectNativeIdle())return
        val now=android.os.SystemClock.elapsedRealtime()
        if(lastNetwork>0&&now-lastNetwork<3000)return
        lastNetwork=now;busy=true;notice=""
        scope.launch{
            try{run(c);phase=withContext(Dispatchers.IO){c.enrollmentPhase()};lease=if(ProjectCandidateMode.foreground)withContext(Dispatchers.IO){c.currentLease()}else null}
            catch(e:CancellationException){throw e}
            catch(_:Exception){withContext(Dispatchers.IO){c.invalidate()};lease=null;slots=emptyList();notice="FAILED";phase=runCatching{withContext(Dispatchers.IO){c.enrollmentPhase()}}.getOrNull()}
            finally{busy=false}
        }
    }
    LaunchedEffect(Unit){
        try{val c=withContext(Dispatchers.IO){ProjectCandidateMode.create(context)};client=c;phase=withContext(Dispatchers.IO){c.enrollmentPhase()}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){notice="CONFIG"}
    }
    LaunchedEffect(foreground,client){
        if(!foreground){lease=null;slots=emptyList();client?.let{withContext(Dispatchers.IO){it.invalidate()}}}
        else while(true){
            delay(1000)
            val c=client?:continue
            if(!busy&&phase==EnrollmentPhase.BOUND&&projectNativeIdle()){
                lease=withContext(Dispatchers.IO){c.currentLease()}
                if(lease==null&&android.os.SystemClock.elapsedRealtime()-lastNetwork>=60_000L)
                    action{check(withContext(Dispatchers.IO){it.refresh()});readSlots(it)}
            }
        }
    }
    Text(tr("প্রজেক্ট লাইসেন্স","Project license"),style=MaterialTheme.typography.headlineSmall)
    Text(BuildConfig.TGP_PROJECT_ID)
    Text(tr("লাইসেন্স ও স্লট পরীক্ষা। অনুমোদিত private build-এ শুধু Telegram লগইন পরীক্ষা। পোস্টিং বন্ধ।","License and slot acceptance. Private approved build may test login only. Posting remains locked."))
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(notice=="CONFIG")Text(tr("প্রজেক্ট কনফিগ বা পুরোনো ডেটা যাচাই প্রয়োজন। ডেটা মুছবেন না।","Project configuration or legacy data needs review. Do not clear data."))
    if(notice=="FAILED")Text(tr("অনুরোধ ব্যর্থ বা অনিশ্চিত। পুনরায় যাচাই করুন।","Request failed or unconfirmed. Verify again."))
    when(phase){
        EnrollmentPhase.NEW->{
            OutlinedTextField(code,{code=it.take(50)},label={Text(tr("অ্যাক্টিভেশন কী","Activation key"))},singleLine=true,visualTransformation=PasswordVisualTransformation(),enabled=!busy&&foreground)
            Button(enabled=!busy&&foreground&&ProjectLicenseProtocol.validCode(code.trim()),onClick={val value=code.trim();code="";action{withContext(Dispatchers.IO){it.activate(value)};check(withContext(Dispatchers.IO){it.refresh()});readSlots(it)}}){Text(tr("সক্রিয় করুন","Activate"))}
        }
        EnrollmentPhase.PENDING->Button(enabled=!busy&&foreground,onClick={action{withContext(Dispatchers.IO){it.recover()};check(withContext(Dispatchers.IO){it.refresh()});readSlots(it)}}){Text(tr("সংযোগ উদ্ধার","Recover binding"))}
        EnrollmentPhase.BOUND->{
            Button(enabled=!busy&&foreground&&projectNativeIdle(),onClick={action{check(withContext(Dispatchers.IO){it.refresh()});readSlots(it)}}){Text(tr("অনলাইনে যাচাই","Verify online"))}
            val l=lease
            if(l!=null&&foreground){
                Text(tr("প্যাকেজ / ব্যবহৃত স্লট: ","Package / used slots: ")+l.limit+" / "+used)
                Button(enabled=!busy&&projectNativeIdle()&&pendingSlot==null&&used<l.limit,onClick={val id=UUID.randomUUID().toString();pendingSlot=id;action{withContext(Dispatchers.IO){it.slotAction("allocate",id)};readSlots(it)}}){Text(tr("স্লট বরাদ্দ","Reserve slot"))}
                for((id,state) in slots){
                    Text(id+" · "+state,style=MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled=!busy&&projectNativeIdle()&&state=="available",onClick={action{withContext(Dispatchers.IO){it.slotAction("check",id)};readSlots(it)}}){Text(tr("অনুমতি যাচাই","Check permission"))}
                    val logoutObserved=projectNativeLogoutConfirmed(UUID.fromString(id))
                    if(logoutObserved)Text(tr("লগআউট নিশ্চিত (এই অ্যাপ চালু থাকা পর্যন্ত)","Logout observed (this app process only)"))
                    OutlinedButton(enabled=!busy&&projectNativeIdle()&&state!="release-pending",onClick={action{check(withContext(Dispatchers.IO){it.requestSlotRetirement(UUID.fromString(id),logoutObserved)});readSlots(it)}}){Text(tr("স্লট মুক্তির অনুরোধ","Request release"))}
                }
            }
            client?.let { ProjectNativeLoginPanel(bn,it,slots.filter{row->row.second=="available"}.map{row->row.first},foreground&&!busy&&l!=null) }
        }
        null->Unit
    }
}
