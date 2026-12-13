package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nativeautoposter.pro.BuildConfig
import kotlinx.coroutines.*
import java.util.Base64

/** Only the separate candidate package can enter this flow. Production endpoint and
 * public trust root are reviewed release constants, never entered by a customer.
 * Owner-provided public trust metadata reviewed; live signer acceptance completed; isolated candidate enrollment enabled. */
internal object CommercialCandidateConfig {
    private const val ORIGIN="https://api.tgautopost.eu.cc"
    private const val KID="tgpo-70d1c2ac77d4d3895cb8412e"
    private const val SPKI="MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE4TQJctnFhqghNMgOUxD0HDhUQxfRbOauQEtsZnZfwt7LkbfRVBVNax9FPVNY5zoW1DiN7n_dOXyygdpOYuSZpQ"
    private const val COMMERCIAL_ACTIVATION_ENABLED=true
    // Release gates: product's own registered Telegram application credentials;
    // never prompt customers for API credentials. No sample or borrowed pair.
    // Private owner-controlled login acceptance; public CI always leaves this false.
    private const val OWNED_TEXT_ENABLED=false
    private const val OWNED_MEDIA_ENABLED=false
    private const val OWNED_FORWARD_ENABLED=false
    private const val OWNED_SCHEDULE_CONTROL_ENABLED=false
    private const val GROUP_SINGLE_TEXT_ENABLED=false
    fun groupSingleTextEnabled(context:Context)=(GROUP_SINGLE_TEXT_ENABLED||BuildConfig.CUSTOMER_PRIVATE_GROUP_SINGLE_TEXT)&&appConfig(context)!=null
    fun groupSingleMediaEnabled(context:Context)=groupSingleTextEnabled(context)&&BuildConfig.CUSTOMER_PRIVATE_GROUP_SINGLE_MEDIA
    fun ownedScheduleControlEnabled(context:Context)=(OWNED_SCHEDULE_CONTROL_ENABLED||BuildConfig.CUSTOMER_PRIVATE_OWNED_CONTENT)&&appConfig(context)!=null
    fun ownedForwardEnabled(context:Context)=(OWNED_FORWARD_ENABLED||BuildConfig.CUSTOMER_PRIVATE_OWNED_CONTENT)&&appConfig(context)!=null
    fun ownedScheduledForwardEnabled(context:Context)=ownedForwardEnabled(context)&&ownedScheduleControlEnabled(context)
    fun ownedMediaEnabled(context:Context)=(OWNED_MEDIA_ENABLED||BuildConfig.CUSTOMER_PRIVATE_OWNED_CONTENT)&&appConfig(context)!=null
    fun ownedTextEnabled(context:Context)=(OWNED_TEXT_ENABLED||BuildConfig.CUSTOMER_PRIVATE_OWNED_CONTENT)&&appConfig(context)!=null
    /** Private owner acceptance only: immediate/explicit once text, never media,
     * forwarding, groups or unattended recurring dispatch. */
    fun privateOwnedTextAllowed(context:Context,chatId:Long,at:Int):Boolean =
        appConfig(context)!=null&&PrivateOwnedTextRules.allowed(BuildConfig.CUSTOMER_PRIVATE_OWNED_TEXT,
            BuildConfig.CUSTOMER_PRIVATE_OWNED_TEXT_CHAT,chatId,at,BuildConfig.CUSTOMER_PRIVATE_OWNED_ONCE,
            System.currentTimeMillis()/1000L)
    fun privateOwnedScheduleAllowed(context:Context,chatId:Long):Boolean =
        appConfig(context)!=null&&PrivateOwnedTextRules.controlAllowed(BuildConfig.CUSTOMER_PRIVATE_OWNED_TEXT,
            BuildConfig.CUSTOMER_PRIVATE_OWNED_ONCE,BuildConfig.CUSTOMER_PRIVATE_OWNED_TEXT_CHAT,chatId)
    fun appConfig(context:Context):SavedApiConfig? {
        if(ProjectCandidateMode.selected(context)||!isCandidate(context)||!BuildConfig.CUSTOMER_PRIVATE_LOGIN)return null
        val id=BuildConfig.CUSTOMER_TELEGRAM_API_ID
        val hash=BuildConfig.CUSTOMER_TELEGRAM_API_HASH
        if(id<=0||!hash.matches(Regex("[0-9a-fA-F]{32}")))return null
        return SavedApiConfig(id,hash)
    }
    fun isCandidate(context:Context)=BuildConfig.COMMERCIAL_CANDIDATE &&
        context.packageName=="com.nativeautoposter.pro.customer" &&
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE==0
    fun create(context:Context):CommercialLicenseClient? {
        if(ProjectCandidateMode.selected(context)||!COMMERCIAL_ACTIVATION_ENABLED||!isCandidate(context)||ORIGIN.isEmpty()||KID.isEmpty()||SPKI.isEmpty())return null
        val key=Base64.getUrlDecoder().decode(SPKI)
        require(CommercialDeviceProof.b64(key)==SPKI)
        return CommercialLicenseClient(context.applicationContext,ORIGIN,mapOf(KID to key))
    }
}
/** Single process owner. Only called on main. IO finishes even if an Activity is
 * recreated; do not discard an uncertain activation. No work starts in background. */
internal object CustomerLicenseOwner {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var client:CommercialLicenseClient?=null
    private var timer:Job?=null
    private var initialized=false
    var initializationComplete by mutableStateOf(false);private set
    var isForeground by mutableStateOf(false);private set
    private val foreground get()=isForeground
    private var lastAttempt:Long?=null
    private var sampledAt:Long?=null
    var configured by mutableStateOf(false);private set
    var busy by mutableStateOf(false);private set
    var status by mutableStateOf<CommercialLicenseStatus?>(null);private set
    var notice by mutableStateOf("NONE");private set
    var slots by mutableStateOf<List<AccountSlot>>(emptyList());private set
    fun allows(scope:AccountScope):Boolean =
        foreground&&!busy&&status?.lease!=null&&client?.canStart(scope)==true
    fun permitsOperation(scope:AccountScope,operation:CommercialOperation):Boolean =
        foreground&&!busy&&status?.lease!=null&&client?.permitsOperation(scope,operation)==true
    fun remainingMillis(scope:AccountScope):Long = if(allows(scope))client?.remainingMillis(scope)?:0L else 0L
    suspend fun verifyNativeIdentity(scope:AccountScope,id:Long):Boolean {
        val c=client ?: return false
        val (ok,snapshot)=withContext(Dispatchers.IO){
            val verified=c.verifyNativeIdentity(scope,id)
            verified to if(verified)c.eligibleSlots() else emptyList()
        }
        if(!ok)return false
        if(client!==c||!allows(scope)){c.disconnect(scope);return false}
        // Publish only the matching, still-authorized verified slot snapshot.
        slots=snapshot
        return true
    }
    fun disconnected(scope:AccountScope){client?.disconnect(scope)}

    fun initialize(context:Context){
        if(initialized)return
        initialized=true
        try{client=CommercialCandidateConfig.create(context)}
        catch(_:Exception){notice="CONFIG";initializationComplete=true;return}
        configured=client!=null
        initializationComplete=true
        if(!configured)return
        runAction(false){ c -> statusRead(c) }
    }
    private suspend fun statusRead(c:CommercialLicenseClient){
        try{
            val sample=SystemClock.elapsedRealtime()
            val result=withContext(Dispatchers.IO){
                val current=c.status()
                if(current.lease==null)c.invalidate()
                current to if(current.lease!=null)c.eligibleSlots() else emptyList()
            }
            sampledAt=sample;status=result.first;slots=result.second
        }catch(e:Exception){
            c.invalidate();sampledAt=null;status=null;slots=emptyList()
            throw e
        }
    }
    private fun runAction(network:Boolean,action:suspend (CommercialLicenseClient)->Unit){
        val c=client?:return
        if(busy||(network&&!foreground))return
        timer?.cancel();timer=null
        nativeCommercialStop()
        busy=true;notice="NONE"
        if(network)lastAttempt=SystemClock.elapsedRealtime()
        scope.launch {
            try{action(c)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){
                notice="FAILED"
                try{statusRead(c)}catch(e:CancellationException){throw e}catch(_:Exception){c.invalidate();status=null;slots=emptyList();notice="STORAGE"}
            }finally{
                busy=false
                if(foreground)plan()
            }
        }
    }
    fun activate(code:String){
        if(status?.phase!=EnrollmentPhase.NEW||!CommercialDeviceProof.validCode(code))return
        if(cooldown()>0){notice="COOLDOWN";return}
        runAction(true){ c->
            withContext(Dispatchers.IO){c.activate(code)}
            statusRead(c)
            if(foreground){
                lastAttempt=SystemClock.elapsedRealtime()
                val ok=withContext(Dispatchers.IO){c.renew()}
                statusRead(c);notice=if(ok)"VERIFIED" else "FAILED"
            }
        }
    }
    fun recover(){
        if(status?.phase!=EnrollmentPhase.PENDING)return
        if(cooldown()>0){notice="COOLDOWN";return}
        runAction(true){c->
            withContext(Dispatchers.IO){c.recover()}
            statusRead(c)
            if(foreground){
                lastAttempt=SystemClock.elapsedRealtime()
                val ok=withContext(Dispatchers.IO){c.renew()}
                statusRead(c);notice=if(ok)"VERIFIED" else "FAILED"
            }
        }
    }
    fun reserveSlot(){
        if(status?.lease==null||!foreground)return
        runAction(false){c->
            val ok=withContext(Dispatchers.IO){c.reserveSlot()}
            statusRead(c);notice=if(ok)"RESERVED" else "SLOT_DENIED"
        }
    }
    fun releaseUnusedSlot(scope:AccountScope){
        if(busy||!foreground||status?.lease==null||!nativeCommercialIdle())return
        if(slots.none{it.scope==scope&&it.phase==SlotPhase.RESERVED&&it.providerId==null})return
        runAction(false){c->
            val ok=withContext(Dispatchers.IO){c.releaseUnusedSlot(scope)}
            statusRead(c);notice=if(ok)"UNUSED_RELEASED" else "RELEASE_DENIED"
        }
    }
    fun releaseLoggedOutSlot(scope:AccountScope){
        if(busy||!foreground||status?.lease==null||!nativeCommercialIdle())return
        val proof=nativeCommercialLogoutProof(scope)?:return
        if(slots.none{it.scope==scope&&it.phase==SlotPhase.VERIFIED&&it.providerId==proof.accountId})return
        runAction(false){c->
            val ok=withContext(Dispatchers.IO){c.releaseLoggedOutSlot(proof)}
            if(ok)nativeCommercialForgetLogoutProof(scope)
            statusRead(c);notice=if(ok)"LOGGED_OUT_RELEASED" else "LOGGED_OUT_DENIED"
        }
    }
    private fun cooldown():Long {
        val last=lastAttempt?:return 0L
        return (CommercialRenewalRules.RETRY_MS-(SystemClock.elapsedRealtime()-last)).coerceAtLeast(0L)
    }
    fun renew(){
        if(status?.phase!=EnrollmentPhase.BOUND||cooldown()>0)return
        runAction(true){c->
            val ok=withContext(Dispatchers.IO){c.renew()}
            statusRead(c);notice=if(ok)"VERIFIED" else "FAILED"
        }
    }
    fun refresh(){
        runAction(false){c->statusRead(c)}
    }
    fun verifyOnline(){
        if(!foreground||busy||status?.phase!=EnrollmentPhase.BOUND)return
        if(cooldown()>0){notice="COOLDOWN";return}
        renew()
    }
    fun foregroundChanged(value:Boolean){
        if(value==foreground)return
        timer?.cancel();timer=null
        if(!value){
            val retained=!busy&&nativeCommercialPauseForCode()
            isForeground=false
            if(!retained)nativeCommercialStop()
        }else{
            isForeground=true
            val resumed=nativeCommercialResumePaused()
            if(configured&&!busy){
                if(resumed)plan() else refresh()
            }
        }
    }
    private fun plan(){
        timer?.cancel();timer=null
        val current=status?:return
        if(!foreground||busy||current.phase!=EnrollmentPhase.BOUND)return
        // Re-read local monotonic lease status at resume/expiry; no network timer in background.
        val age=(SystemClock.elapsedRealtime()-(sampledAt?:SystemClock.elapsedRealtime())).coerceAtLeast(0L)
        val wait=CommercialRenewalRules.remainingDelay(current,age,cooldown())?:return
        timer=scope.launch {
            delay(wait)
            timer=null
            if(foreground&&!busy)renew()
        }
    }
}
internal fun commercialForegroundChanged(context:Context,foreground:Boolean){
    if(CommercialCandidateConfig.isCandidate(context)){
        if(ProjectCandidateMode.selected(context)){CustomerLicenseOwner.foregroundChanged(false);ProjectCandidateMode.foregroundChanged(foreground)}
        else CustomerLicenseOwner.foregroundChanged(foreground)
    }
}
@Composable internal fun CommercialActivationPanel(bn:Boolean){
    val modeContext=LocalContext.current
    if(ProjectCandidateMode.selected(modeContext)){ProjectActivationPanel(bn);return}
    val context=LocalContext.current
    val tr:(String,String)->String={b,e->if(bn)b else e}
    LaunchedEffect(Unit){CustomerLicenseOwner.initialize(context.applicationContext)}
    val state=CustomerLicenseOwner.status
    val working=CustomerLicenseOwner.busy
    var packageDetails by remember { mutableStateOf(false) }
    var verifyConfirm by remember { mutableStateOf(false) }
    var code by remember(CustomerLicenseOwner.isForeground){mutableStateOf("")}
    DisposableEffect(Unit){onDispose{code=""}}
    Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.primaryContainer,contentColor=MaterialTheme.colorScheme.onPrimaryContainer)){
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(tr("আপনার ওয়ার্কস্পেস","YOUR WORKSPACE"),style=MaterialTheme.typography.labelMedium)
            Text(if(state?.lease!=null)tr("স্বাগতম","Welcome back")else tr("শুরু করুন","Get started"),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
            Text(tr("লাইসেন্স, অ্যাকাউন্ট ও পোস্টিং এক জায়গায়।","Your license, accounts and posting in one place."),style=MaterialTheme.typography.bodyMedium)
            Surface(shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surface){
                Text(tr("পরীক্ষামূলক সংস্করণ","Acceptance build"),modifier=Modifier.padding(horizontal=12.dp,vertical=8.dp),color=MaterialTheme.colorScheme.onSurface,style=MaterialTheme.typography.labelMedium)
            }
        }
    }
    if(!CustomerLicenseOwner.initializationComplete){
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(tr("নিরাপদ সেটআপ যাচাই হচ্ছে…","Checking secure setup…"),style=MaterialTheme.typography.bodyMedium)
        return
    }
    if(!CustomerLicenseOwner.configured){
        Text(tr("এই customer build এখনো provision করা হয়নি। কোনো activation বা Telegram login চালু নয়।","This build is not an eligible signed customer candidate. Activation and Telegram login are locked."),color=MaterialTheme.colorScheme.error)
        return
    }
    Text(tr("লাইসেন্স ও প্যাকেজ","License & package"),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
    if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
    when(state?.phase){
        EnrollmentPhase.NEW->{
            Text(tr("অ্যাডমিন থেকে পাওয়া একবার ব্যবহারযোগ্য Activation Key দিন।","Enter the one-time activation key from the administrator."))
            OutlinedTextField(value=code,onValueChange={code=it.take(50)},label={Text(tr("অ্যাক্টিভেশন কী","Activation key"))},
                singleLine=true,enabled=!working,shape=RoundedCornerShape(14.dp),visualTransformation=PasswordVisualTransformation(),
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),modifier=Modifier.fillMaxWidth())
            Button(enabled=!working&&CommercialDeviceProof.validCode(code.trim()),onClick={
                val value=code.trim();code="";CustomerLicenseOwner.activate(value)
            },modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(14.dp)){Text(tr("অ্যাক্টিভেশন যাচাই করুন","Verify activation"))}
        }
        EnrollmentPhase.PENDING->{
            Text(tr("আগের অ্যাক্টিভেশনের ফল অনিশ্চিত। একই ফোনের key দিয়ে বিদ্যমান সংযোগ উদ্ধারের চেষ্টা করুন। নতুন key তৈরি হবে না।","Previous activation is unconfirmed. Try recovering the existing binding using this phone's key. No new key is created."),color=MaterialTheme.colorScheme.error)
            OutlinedButton(enabled=!working,onClick={CustomerLicenseOwner.recover()},modifier=Modifier.fillMaxWidth()){
                Text(tr("বিদ্যমান সংযোগ উদ্ধার","Recover existing binding"))
            }
            Text(tr("সফল না হলে অন্তত ৫ মিনিট পরে চেষ্টা করুন বা অ্যাডমিনের সহায়তা নিন।","If unsuccessful, retry after at least five minutes or contact the administrator."),style=MaterialTheme.typography.bodySmall)
        }
        EnrollmentPhase.BOUND->{
            val lease=state.lease
            OutlinedCard(Modifier.fillMaxWidth()){
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(if(lease!=null)tr("যাচাইকৃত অস্থায়ী লাইসেন্স","Verified temporary lease")else tr("অনলাইন যাচাই প্রয়োজন","Online verification required"),style=MaterialTheme.typography.titleMedium)
                    if(lease!=null){
                        Text(lease.limit.toString()+" "+tr("অ্যাকাউন্টের প্যাকেজ","account package"),style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                        Text(tr("বরাদ্দ স্লট: ","Allocated slots: ")+lease.allocated+" / "+lease.limit,style=MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(progress={ (lease.allocated.toFloat()/lease.limit.coerceAtLeast(1)).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                        Text(tr("স্লট বরাদ্দের পরে Telegram-এ আলাদাভাবে সংযোগ করতে হবে।","An allocated slot still needs a Telegram connection."),style=MaterialTheme.typography.bodySmall)
                        val verifiedSlots=CustomerLicenseOwner.slots.count{it.phase==SlotPhase.VERIFIED}
                        Text(tr("আগে যাচাইকৃত স্লট: ","Previously verified slots: ")+verifiedSlots,style=MaterialTheme.typography.bodyMedium)
                        Text(if(CommercialCandidateConfig.groupSingleTextEnabled(context))
                            tr("অনুমোদিত একক গ্রুপ পোস্ট পরীক্ষা চালু।","Reviewed single group posting acceptance available.")
                            else tr("এই বিল্ডে গ্রুপে প্রেরণ বন্ধ।","Group sending is locked in this build."),style=MaterialTheme.typography.bodySmall)
                        TextButton(onClick={packageDetails=!packageDetails}){
                            Text(if(packageDetails)tr("প্যাকেজের তথ্য লুকান","Hide package details")else tr("প্যাকেজের বিস্তারিত","Package details"))
                        }
                        if(packageDetails){
                            Text(tr("লাইসেন্সে অনুমোদিত ফিচার","License entitlements"),style=MaterialTheme.typography.titleSmall)
                            val features=listOf(PostingFeature.TEXT to tr("টেক্সট","Text"),PostingFeature.MEDIA to tr("মিডিয়া","Media"),PostingFeature.ONCE to tr("একবারের শিডিউল","Once scheduling"),PostingFeature.DAILY to tr("দৈনিক পরিকল্পনার লাইসেন্স","Daily plan entitlement"),PostingFeature.WEEKLY to tr("সাপ্তাহিক পরিকল্পনার লাইসেন্স","Weekly plan entitlement"))
                            features.forEach { (feature,label) ->
                                Text(label+" · "+if(FeaturePolicy.allows(lease.featureMask,feature))tr("অনুমোদিত","Allowed") else tr("বন্ধ","Disabled"),style=MaterialTheme.typography.bodySmall)
                            }
                            Text(tr("এটি লাইসেন্সের অনুমতি, প্রেরণের নিশ্চয়তা নয়। Daily/Weekly শুধু পর্যালোচনার রিমাইন্ডার; নিজে থেকে পোস্ট পাঠায় না।","Entitlements do not indicate live sending availability. Daily/weekly are review reminders, not automatic posting."),style=MaterialTheme.typography.bodySmall)
                            Text(tr("এই lease-এর মেয়াদ: ","This lease expires: ")+java.time.Instant.ofEpochSecond(lease.expiresAt).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime())
                            Text(tr("এটি সাবস্ক্রিপশনের শেষ তারিখ নয়।","This is not the subscription expiry date."),style=MaterialTheme.typography.bodySmall)
                        }
                        Text(tr("বরাদ্দের জন্য অবশিষ্ট: ","Remaining allocation: ")+(lease.limit-lease.allocated).coerceAtLeast(0))
                        if(lease.allocated>lease.limit)Text(tr("নিষ্ক্রিয় অতিরিক্ত স্লট: ","Parked slots: ")+(lease.allocated-lease.limit))
                        Button(enabled=!working&&lease.allocated<lease.limit,onClick={CustomerLicenseOwner.reserveSlot()},modifier=Modifier.fillMaxWidth()){
                            Text(tr("অ্যাকাউন্ট স্লট যোগ করুন","Add account slot"))
                        }
                        Text(tr("খালি স্লট সরানো যায়। ব্যবহৃত স্লটের জন্য প্রথমে Telegram লগআউট সম্পন্ন করে আলাদাভাবে স্লট মুক্ত করুন।","Unused slots can be released. For a used slot, complete Telegram logout, then separately release the slot."),style=MaterialTheme.typography.bodySmall)

                    }else Text(tr("মেয়াদ শেষ, নেটওয়ার্ক সমস্যা বা অনুমতি বাতিল হলে নতুন কাজ বন্ধ থাকবে।","Expired, unavailable or revoked authorization blocks new work."))
                }
            }
            OutlinedButton(enabled=!working&&CustomerLicenseOwner.isForeground,onClick={verifyConfirm=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){
                Text(tr("অনলাইনে লাইসেন্স যাচাই","Verify license online"))
            }
            if(verifyConfirm)AlertDialog(
                onDismissRequest={verifyConfirm=false},
                title={Text(tr("লাইসেন্স যাচাই করবেন?","Verify license?"))},
                text={Text(tr("চলমান Telegram সংযোগ বন্ধ হতে পারে। কোনো অ্যাকাউন্ট বা ডেটা মুছে যাবে না।","An active Telegram connection may close. No account or data will be deleted."))},
                confirmButton={TextButton(onClick={verifyConfirm=false;CustomerLicenseOwner.verifyOnline()}){Text(tr("যাচাই করুন","Verify"))}},
                dismissButton={TextButton(onClick={verifyConfirm=false}){Text(tr("বাতিল","Cancel"))}}
            )
            if(packageDetails)Text(tr("অ্যাপ সামনে থাকলে অনলাইন যাচাই হবে। ব্যর্থ হলে অন্তত ৫ মিনিট পর আবার চেষ্টা করা হবে।","Online renewal runs while foregrounded. Failed attempts have a cooldown of at least five minutes."),style=MaterialTheme.typography.bodySmall)
        }
        null->Text(tr("নিরাপদ স্টোরেজ যাচাই প্রয়োজন।","Secure storage must be checked."))
    }
    when(CustomerLicenseOwner.notice){
        "FAILED"->Text(tr("যাচাই ব্যর্থ বা অনিশ্চিত। ফোনের সময় ও ইন্টারনেট দেখুন। প্রয়োজনে অ্যাডমিনের সঙ্গে যোগাযোগ করুন।","Verification failed or is unconfirmed. Check phone time and internet; contact the administrator if needed."),color=MaterialTheme.colorScheme.error)
        "STORAGE"->Text(tr("স্টোরেজ পড়া যায়নি; অ্যাপের ডেটা মুছবেন না।","Storage could not be read; do not clear app data."),color=MaterialTheme.colorScheme.error)
        "COOLDOWN"->Text(tr("আগের অনুরোধের পর অন্তত ৫ মিনিট অপেক্ষা করে পুনরায় চেষ্টা করুন।","Wait at least five minutes after the previous request before retrying."),color=MaterialTheme.colorScheme.error)
        "RESERVED"->Text(tr("খালি স্লট বরাদ্দ হয়েছে।","Empty slot allocated."))
        "LOGGED_OUT_RELEASED"->Text(tr("লগআউট করা স্লট মুক্ত হয়েছে। অ্যাপের নিজস্ব রেকর্ড মোছা হয়নি।","Logged-out slot released. App-owned records were not deleted."))
        "LOGGED_OUT_DENIED"->Text(tr("স্লট মুক্ত করা যায়নি। পরিচয় ও অনিশ্চিত পোস্টের রেকর্ড যাচাই করুন।","Slot could not be released. Check identity and unresolved post records."),color=MaterialTheme.colorScheme.error)
        "UNUSED_RELEASED"->Text(tr("অব্যবহৃত স্লট মুক্ত হয়েছে।","Unused slot released."))
        "RELEASE_DENIED"->Text(tr("স্লটটি অব্যবহৃত বলে নিশ্চিত করা যায়নি। কোনো ডেটা মোছা হয়নি।","Could not prove the slot was unused. No data was deleted."),color=MaterialTheme.colorScheme.error)
        "SLOT_DENIED"->Text(tr("স্লট সীমা বা লাইসেন্স অনুমতি নেই।","Slot limit or license authorization denied."),color=MaterialTheme.colorScheme.error)
        "VERIFIED"->Text(tr("সর্বশেষ লাইসেন্স যাচাই সফল।","Latest license verification succeeded."))
    }
    HorizontalDivider()
    if(state?.phase==EnrollmentPhase.BOUND) CommercialNativeLoginPanel(bn)
    OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp)){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(tr("বর্তমান বিল্ডের সীমা","Current build limits"),style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.SemiBold)
            if(CommercialCandidateConfig.ownedTextEnabled(context)){
                Text(tr("নিজস্ব চ্যানেলে একক টেক্সট ও অনুমোদিত একবারের শিডিউল উপলব্ধ; লাইসেন্স ও Telegram অনুমতি প্রয়োজন।","Owned-channel single text and eligible once scheduling are available, subject to license and Telegram permissions."),style=MaterialTheme.typography.bodySmall)
            }
            if(CommercialCandidateConfig.ownedMediaEnabled(context)){
                Text(tr("নিজস্ব চ্যানেলে একক ছবি/ভিডিও উপলব্ধ।","Owned-channel single photo/video is available."),style=MaterialTheme.typography.bodySmall)
            }
            if(CommercialCandidateConfig.ownedForwardEnabled(context)){
                Text(if(CommercialCandidateConfig.ownedScheduledForwardEnabled(context))
                    tr("নিজস্ব চ্যানেলের মধ্যে একটি ফরোয়ার্ড এখনই বা একবারের শিডিউলে জমা দেওয়া যায়।","One forward between owned channels can be submitted now or as a once schedule.")
                    else tr("নিজস্ব চ্যানেলের মধ্যে এখনই ফরোয়ার্ড করা যায়।","Immediate forwarding between owned channels is available."),style=MaterialTheme.typography.bodySmall)
            }
            Text(tr("নিজস্ব ফোরামের যাচাইকৃত খোলা টপিকে একবারের টেক্সট পোস্ট করা যায়। গ্রুপ শিডিউল বন্ধ।","One reviewed text post is available in an open topic of an owned forum. Group scheduling is locked."),style=MaterialTheme.typography.bodySmall)
            Text(if(CommercialCandidateConfig.appConfig(context)!=null)
                if(CommercialCandidateConfig.groupSingleTextEnabled(context))
                    if(CommercialCandidateConfig.groupSingleMediaEnabled(context))
                    tr("Telegram লগইন ও অনুমোদিত একক টেক্সট/ছবি/ভিডিও পোস্ট পরীক্ষা চালু। সদস্যের সংশ্লিষ্ট অনুমতি প্রয়োজন। Daily/Weekly শুধু স্থানীয় রিমাইন্ডার।","Telegram login and reviewed single text/photo/video acceptance available, subject to the member's specific permissions. Daily/weekly are local review reminders only.")
                else tr("Telegram লগইন ও অনুমোদিত একক টেক্সট পোস্ট পরীক্ষা চালু। মিডিয়া বন্ধ।","Telegram login and reviewed single text acceptance available. Media is locked.")
                else tr("Telegram লগইন পরীক্ষা চালু। গ্রুপে প্রেরণ বন্ধ।","Telegram login acceptance is available. Group sending is locked.")
                else tr("লাইসেন্স যাচাই করা যাবে। Telegram login, posting ও scheduling এখনো বন্ধ।","License enrollment is available. Telegram login, posting and scheduling remain locked."),
                style=MaterialTheme.typography.bodySmall)
        }
    }
}
