package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** One owner session for this process. Application context only; no Activity/credential retention. */
private object OwnerPilot {
    var snapshot by mutableStateOf(AuthSnapshot()); private set
    private var session: TdlibSession? = null
    private var catalog:OwnerSlotStore?=null
    private val idleHandler=Handler(Looper.getMainLooper())
    private val idleTask=Runnable { session?.closeIfIdle(); Unit }
    fun foregroundChanged(foreground:Boolean,closeIdle:Boolean) {
        idleHandler.removeCallbacks(idleTask)
        if(!foreground && closeIdle)idleHandler.postDelayed(idleTask,OwnerIdlePolicy.GRACE_MS)
    }
    var slots by mutableStateOf<List<UUID>>(emptyList()); private set
    var boundSlots by mutableStateOf<Set<UUID>>(emptySet()); private set
    suspend fun refreshBindings() {
        val store=checkNotNull(catalog)
        boundSlots=withContext(Dispatchers.IO){store.boundSlots()}
    }
    var selected by mutableStateOf(OwnerSlotRules.LEGACY); private set
    suspend fun initialize(context:Context) {
        if(catalog!=null)return
        val store=OwnerSlotStore(context)
        val (ids,bound)=withContext(Dispatchers.IO){store.list() to store.boundSlots()}
        if(catalog==null){catalog=store;slots=ids;boundSlots=bound}
    }
    suspend fun addSlot() {
        check(session==null)
        val ids=withContext(Dispatchers.IO){checkNotNull(catalog).add()}
        check(session==null)
        slots=ids; select(ids.last())
    }
    fun select(id:UUID) {
        check(session==null && id in slots)
        selected=id; snapshot=AuthSnapshot(); lastClosure="NONE"
    }
    var lastClosure by mutableStateOf("NONE"); private set
    fun start(context: Context,restoreSaved:Boolean) {
        check(session == null)
        val created = TdlibSession(context.applicationContext,selected,checkNotNull(catalog),restoreSaved) {
            snapshot=it
            if(it.stage==AuthStage.CLOSED) { lastClosure=session?.closureStatus() ?: "NONE"; session=null }
        }
        lastClosure="NONE"
        session=created
        try { created.start() }
        catch(e:Exception) { session=null; snapshot=AuthSnapshot(AuthStage.BLOCKED,error="NATIVE_ERROR"); throw e }
    }
    suspend fun parameters(id:Int,hash:String,rememberConfig:Boolean) { checkNotNull(session).parameters(id,hash,rememberConfig) }
    suspend fun restoreParameters() = checkNotNull(session).restoreParameters()
    fun configurationStatus() = session?.configurationStatus() ?: "NONE"
    fun phone(value:String) { checkNotNull(session).phone(value) }
    fun code(value:String) { checkNotNull(session).code(value) }
    fun password(value:String) { checkNotNull(session).password(value) }
    fun resend() { session?.resend() }
    fun canResend() = session?.resendAvailable()==true
    fun deliveryMethod() = session?.deliveryMethod() ?: "UNKNOWN"
    fun close() { session?.close() }
    fun logout() { session?.logout() }
    suspend fun readGroups() = checkNotNull(session).readMainGroups()
    suspend fun searchChannels(query:String)=checkNotNull(session).searchKnownChannels(query)
    suspend fun inspectDestination(id:Long) = checkNotNull(session).inspectDestination(id)
    suspend fun lastPost()=checkNotNull(session).lastPost()
    suspend fun reviewUncertain(record:OwnerPostRecord,confirmed:Boolean)=checkNotNull(session).reviewUncertain(record,confirmed)
    suspend fun postHistory()=checkNotNull(session).postHistory()
    suspend fun scheduledPosts(id:Long)=checkNotNull(session).scheduledPosts(id)
    suspend fun controlSchedule(id:Long,row:OwnerScheduledRow,at:Int?)=checkNotNull(session).controlSchedule(id,row,at)
    suspend fun postOwnedChannel(id:Long,text:String,at:Int,media:OwnerMediaInput?)=checkNotNull(session).postOwnedChannel(id,text,at,media)
    fun canStart() = session==null
}

internal fun nativeOwnerForegroundChanged(context:Context,foreground:Boolean) {
    if(!TdlibSession.REAL_AUTH_ACCEPTED || context.packageName!="com.nativeautoposter.pro.pilot" ||
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0) return
    val enabled=context.getSharedPreferences("ui_settings",Context.MODE_PRIVATE).getBoolean("owner_close_idle",false)
    OwnerPilot.foregroundChanged(foreground,enabled)
}

@Composable internal fun NativeLoginPanel(bn:Boolean) {
    val context=LocalContext.current
    val tr:(String,String)->String={b,e->if(bn)b else e}
    val allowed=TdlibSession.REAL_AUTH_ACCEPTED && context.packageName=="com.nativeautoposter.pro.pilot" &&
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE==0
    if(!allowed) {
        Text(tr("বাস্তব লগইন এই build-এ বন্ধ। যাচাইকৃত owner-pilot APK প্রয়োজন।","Real login is locked in this build. A verified owner-pilot APK is required."))
        return
    }
    val state=OwnerPilot.snapshot
    val lastClosure=OwnerPilot.lastClosure
    val selected=OwnerPilot.selected
    val slots=OwnerPilot.slots
    val boundSlots=OwnerPilot.boundSlots
    val scope=rememberCoroutineScope()
    val uiPrefs=context.getSharedPreferences("ui_settings",Context.MODE_PRIVATE)
    var closeIdle by remember{mutableStateOf(uiPrefs.getBoolean("owner_close_idle",false))}
    // No saved-state, analytics or logging; optional API configuration is encrypted after GetMe.
    var apiId by remember(state.stage){ mutableStateOf("") }
    var apiHash by remember(state.stage){ mutableStateOf("") }
    var input by remember(state.stage){ mutableStateOf("") }
    var rememberConfig by remember(state.stage){ mutableStateOf(true) }
    var noSavedConfig by remember(state.stage){ mutableStateOf(false) }
    var consent by remember(selected){mutableStateOf(false)}
    var restoreSaved by remember(selected){mutableStateOf(true)}
    var submitting by remember{mutableStateOf(false)}
    var error by remember(state.stage){mutableStateOf(false)}
    var confirmLogout by remember{mutableStateOf(false)}
    var channelQuery by remember(state.stage,state.accountId){mutableStateOf("")}
    var chatSnapshot by remember(state.stage,state.accountId){mutableStateOf<LiveChatSnapshot?>(null)}
    var checkedDestination by remember(state.stage,state.accountId){mutableStateOf<LiveDestinationPermission?>(null)}
    var postText by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf("")}
    var confirmPost by remember(state.stage,state.accountId){mutableStateOf(false)}
    var media by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf<OwnerMediaInput?>(null)}
    var schedule by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf(false)}
    var dateText by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf("")}
    val photoPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){ uri:Uri? -> if(uri!=null)media=OwnerMediaInput(uri,OwnerMediaKind.PHOTO) }
    val videoPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){ uri:Uri? -> if(uri!=null)media=OwnerMediaInput(uri,OwnerMediaKind.VIDEO) }
    val parsedDate=if(schedule)OwnerSchedulePlanner.parseOnce(dateText,java.time.ZoneId.systemDefault()) else 0L
    var plannerTime by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf("09:00")}
    var plannerWeekday by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf<java.time.DayOfWeek?>(null)}
    var plannerOpen by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf(false)}
    var plannerInvalid by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf(false)}
    var lastPost by remember(state.stage,state.accountId){mutableStateOf<OwnerPostRecord?>(null)}
    var journalReady by remember(state.stage,state.accountId){mutableStateOf(false)}
    var reviewTarget by remember(state.stage,state.accountId){mutableStateOf<OwnerPostRecord?>(null)}
    var reviewConfirmed by remember(state.stage,state.accountId){mutableStateOf(false)}
    var history by remember(state.stage,state.accountId){mutableStateOf<List<OwnerPostRecord>?>(null)}
    var scheduledSnapshot by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf<OwnerScheduledSnapshot?>(null)}
    var controlTarget by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf<OwnerScheduledRow?>(null)}
    var controlCancel by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf(false)}
    var controlTime by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf("")}
    var controlStatus by remember(state.stage,state.accountId,checkedDestination?.chatId){mutableStateOf<ScheduleControlOutcome?>(null)}
    var resend by remember(state.stage){mutableStateOf(false)}
    LaunchedEffect(state.stage) {
        if(state.stage==AuthStage.CODE) while(true){resend=OwnerPilot.canResend();delay(1000)}
        if(state.stage==AuthStage.READY) {
            try {OwnerPilot.refreshBindings();lastPost=OwnerPilot.lastPost();journalReady=true}
            catch(e:CancellationException){throw e}
            catch(_:Exception){journalReady=false;error=true}
        }
    }
    fun submit(op:suspend ()->Unit) {
        if(submitting || state.busy)return
        submitting=true;error=false
        scope.launch {
            try {op()} catch(_:TimeoutCancellationException){error=true} catch(e:CancellationException){throw e} catch(_:Exception){error=true}
            finally{submitting=false}
        }
    }
    LaunchedEffect(Unit) {
        try { OwnerPilot.initialize(context.applicationContext) }
        catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    Text(tr("ব্যক্তিগত লাইভ পরীক্ষা · নিজের অ্যাকাউন্টগুলো","Private live pilot · your own accounts"),color=MaterialTheme.colorScheme.primary)
    Text(tr("বরাদ্দ করা স্লট","Allocated slots")+": "+slots.size+" / "+OwnerSlotRules.LIMIT,style=MaterialTheme.typography.titleMedium)
    Text(tr("আগে পরিচয় যাচাই করা","Previously verified")+": "+boundSlots.size+" · "+tr("এখন সংযুক্ত","Connected now")+": "+if(state.stage==AuthStage.READY)"1" else "0")
    Text(tr("আগে যাচাই মানেই এখন লগইন নয়।","Previously verified does not mean currently signed in."),style=MaterialTheme.typography.bodySmall)
    if(slots.isEmpty()) {
        OutlinedButton(enabled=!submitting,onClick={submit{OwnerPilot.initialize(context.applicationContext)}}){Text(tr("অ্যাকাউন্ট তালিকা লোড","Load account slots"))}
    } else {
        Text(tr("একবারে একটি সংযোগ। বদলাতে আগে বর্তমান সংযোগ বন্ধ করুন; লগআউট দরকার নেই।","One connection at a time. Close the current connection before switching; logout is not required."),style=MaterialTheme.typography.bodySmall)
        var expanded by remember{mutableStateOf(false)}
        Box {
            OutlinedButton(enabled=OwnerPilot.canStart()&&!submitting,onClick={expanded=true},modifier=Modifier.fillMaxWidth()){
                Text(tr("নির্বাচিত স্লট","Selected slot")+" "+(slots.indexOf(selected)+1))
            }
            DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
                slots.forEachIndexed { i,id ->
                    DropdownMenuItem(text={Text((if(i==0)tr("১ · আগের অ্যাকাউন্ট","1 · Original account")else tr("স্লট","Slot")+" "+(i+1))+" · "+if(id in boundSlots)tr("আগে যাচাই করা","Previously verified")else tr("পরিচয় যাচাই বাকি","Not verified"))},
                        onClick={expanded=false;OwnerPilot.select(id)})
                }
            }
        }
        OutlinedButton(enabled=OwnerPilot.canStart()&&!submitting&&slots.size<OwnerSlotRules.LIMIT,
            onClick={submit{OwnerPilot.addSlot()}},modifier=Modifier.fillMaxWidth()){
            Text(tr("নতুন অ্যাকাউন্ট স্লট যোগ করুন","Add account slot"))
        }
        Text(tr("প্রথম অ্যাকাউন্ট যাচাইয়ের পর নতুন স্লট যোগ করুন। স্লট মানেই লগইন করা অ্যাকাউন্ট নয়।","Verify the first account before adding slots. A slot is not a signed-in account."),style=MaterialTheme.typography.bodySmall)
    }
    Row {
        Checkbox(checked=closeIdle,onCheckedChange={closeIdle=it;uiPrefs.edit().putBoolean("owner_close_idle",it).apply()})
        Text(tr("Background-এ ২ মিনিট নিষ্ক্রিয় থাকলে সংযোগ বন্ধ করুন (ঐচ্ছিক)।","Optionally disconnect an idle client after 2 minutes in background."))
    }
    if(closeIdle)Text(tr("চলমান কাজ বা authentication বন্ধ হবে না। ফিরে এলে আবার সংযোগ খুলতে হতে পারে; Telegram-এ গৃহীত schedule বাতিল হবে না।","Active operations and authentication are not interrupted. Reconnect when returning; accepted Telegram schedules are not cancelled."),style=MaterialTheme.typography.bodySmall)
    Text(tr("এটি বিক্রির জন্য প্রস্তুত নয়। OTP ও 2FA শুধু এই ফোনে দিন; কখনো কারও কাছে পাঠাবেন না।","Not ready for sale. Enter OTP and 2FA only on this phone; never share them."))
    Text(tr("ব্যক্তিগত পরীক্ষার জন্য স্ক্রিনশট চালু। ছবি শেয়ারের আগে OTP, API hash, 2FA ও ব্যক্তিগত তথ্য ঢেকে দিন।","Screenshots enabled for private troubleshooting. Redact OTP, API hash, 2FA and private information before sharing."),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
    if(lastClosure=="LOGOUT_STATE_AND_CLOSED") Text(tr("Telegram logout state ও Closed নিশ্চিত হয়েছে। Telegram Settings → Devices থেকে session বাতিল হয়েছে কি না যাচাই করুন।","Telegram reported logout state and Closed. Confirm session removal in Telegram Settings → Devices."))
    else if(lastClosure=="CLOSED_ONLY") Text(tr("সংযোগ বন্ধ হয়েছে। এটি Telegram logout নিশ্চিত করে না।","Connection closed. This alone does not establish Telegram logout."))
    if(error || state.error!=null) Text(tr("কাজ সম্পন্ন হয়নি। নিরাপদ কোড: ","Operation not completed. Safe code: ")+(state.error?:"LOCAL_ERROR"),color=MaterialTheme.colorScheme.error)
    if(state.busy || submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
    val enabled=!state.busy&&!submitting
    when(state.stage) {
        AuthStage.START,AuthStage.CLOSED -> {
            if(OwnerPilot.canStart()) {
                Row{Checkbox(checked=consent,onCheckedChange={consent=it});Text(tr("আমি নিজের অ্যাকাউন্টে এই পরীক্ষা অনুমোদন করছি।","I authorize this test on my own account."))}
                Row {Checkbox(checked=restoreSaved,onCheckedChange={restoreSaved=it},enabled=enabled);Text(tr("সংরক্ষিত API তথ্য ব্যবহার করুন; নতুন স্লটে প্রথম স্লটের API তথ্য ব্যবহার ও পরিচয় যাচাইয়ের পরে সংরক্ষণ করুন।","Use saved API configuration; for a new slot reuse the first slot’s app credentials and save them after identity verification."))}
                Button(enabled=consent&&enabled&&slots.isNotEmpty(),onClick={submit{OwnerPilot.start(context,restoreSaved)}},modifier=Modifier.fillMaxWidth()){Text(tr("বাস্তব সংযোগ শুরু","Start real connection"))}
            } else Text(tr("Telegram-এর উত্তর অপেক্ষমাণ।","Awaiting Telegram response."))
        }
        AuthStage.PARAMETERS -> {
            Text(tr("API ID ও Hash অ্যাপের তথ্য, Telegram অ্যাকাউন্টের নয়। প্রথম স্লটে সংরক্ষিত থাকলে নতুন স্লটে আবার লিখতে হবে না।","API ID and hash identify the app, not the Telegram account. New slots can reuse the first slot’s saved configuration."))
            OutlinedButton(enabled=enabled,onClick={submit{noSavedConfig=!OwnerPilot.restoreParameters()}},modifier=Modifier.fillMaxWidth()){Text(tr("সংরক্ষিত API তথ্য ব্যবহার","Use saved API configuration"))}
            if(noSavedConfig || OwnerPilot.configurationStatus()=="NO_SAVED_CONFIG")Text(tr("এই স্লটের জন্য API তথ্য পাওয়া যায়নি। প্রথম স্লটে সংরক্ষণ করুন অথবা এখানে দিন।","No eligible saved API configuration. Save it in the first slot or enter it here."))
            if(OwnerPilot.configurationStatus()=="RESTORE_FAILED")Text(tr("সংরক্ষিত তথ্য পড়া যায়নি। পুরোনো session মুছবেন না।","Saved configuration could not be read. Do not erase the existing session."),color=MaterialTheme.colorScheme.error)
            OutlinedTextField(apiId,{apiId=it.filter(Char::isDigit).take(10)},label={Text("API ID")},singleLine=true,enabled=enabled,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth())
            OutlinedTextField(apiHash,{apiHash=it.take(32)},label={Text("API Hash")},singleLine=true,enabled=enabled,visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),modifier=Modifier.fillMaxWidth())
            Row { Checkbox(checked=rememberConfig,onCheckedChange={rememberConfig=it},enabled=enabled); Text(tr("পরিচয় যাচাই হলে API তথ্য এই ফোনে এনক্রিপ্ট করে রাখুন। প্রথম স্লটে রাখলে নতুন স্লটেও ব্যবহার করা যাবে।","Save encrypted app credentials on this phone after identity verification. Saving in the first slot enables reuse by new slots.")) }
            Button(enabled=enabled&&(apiId.toIntOrNull()?:0)>0&&apiHash.matches(Regex("[0-9a-fA-F]{32}")),onClick={
                val id=apiId.toInt();val hash=apiHash;val save=rememberConfig;apiId="";apiHash=""
                submit{OwnerPilot.parameters(id,hash,save)}
            },modifier=Modifier.fillMaxWidth()){Text(tr("চালিয়ে যান","Continue"))}
        }
        AuthStage.PHONE,AuthStage.CODE,AuthStage.PASSWORD -> {
            val stage=state.stage
            val label=when(stage){AuthStage.PHONE->tr("আন্তর্জাতিক ফোন নম্বর","International phone number");AuthStage.CODE->tr("Telegram-এর লগইন কোড","Telegram login code");else->tr("2FA পাসওয়ার্ড","2FA password")}
            if(stage==AuthStage.CODE)Text(when(OwnerPilot.deliveryMethod()) {
                "TELEGRAM" -> tr("Telegram-এর অন্য লগইন করা ডিভাইসে কোড দেখুন।","Check the code on another signed-in Telegram device.")
                "SMS" -> tr("Telegram SMS কোড পাঠানোর পদ্ধতি জানিয়েছে।","Telegram reports SMS as the delivery method.")
                "CALL" -> tr("Telegram কলভিত্তিক কোডের পদ্ধতি জানিয়েছে।","Telegram reports a call-based delivery method.")
                else -> tr("Telegram নির্দেশিত কোডের পদ্ধতি অনুসরণ করুন। SMS নিশ্চিত নয়।","Follow Telegram’s indicated delivery method. SMS is not guaranteed.")
            })
            OutlinedTextField(input,{input=it.take(if(stage==AuthStage.PHONE)16 else if(stage==AuthStage.CODE)32 else 256)},label={Text(label)},singleLine=true,enabled=enabled,visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),modifier=Modifier.fillMaxWidth())
            val valid=if(stage==AuthStage.PHONE)input.matches(Regex("\\+[1-9][0-9]{6,14}"))else input.isNotEmpty()
            Button(enabled=enabled&&valid,onClick={
                val value=input;input=""
                submit{when(stage){AuthStage.PHONE->OwnerPilot.phone(value);AuthStage.CODE->OwnerPilot.code(value);else->OwnerPilot.password(value)}}
            },modifier=Modifier.fillMaxWidth()){Text(tr("যাচাই করুন","Verify"))}
            if(stage==AuthStage.CODE)TextButton(enabled=enabled&&resend,onClick={submit{OwnerPilot.resend()}}){Text(tr("কোড পুনরায় পাঠান","Resend code"))}
        }
        AuthStage.VERIFY_IDENTITY -> Text(tr("Telegram পরিচয় যাচাই হচ্ছে।","Verifying Telegram identity."))
        AuthStage.READY -> {
            Text(tr("Telegram পরিচয় যাচাই হয়েছে।","Telegram identity verified."),style=MaterialTheme.typography.titleLarge)
            when(OwnerPilot.configurationStatus()) {
                "SAVED" -> Text(tr("API তথ্য নিরাপদে সংরক্ষিত হয়েছে।","API configuration saved securely."))
                "SAVE_FAILED" -> Text(tr("API তথ্য সংরক্ষণ করা যায়নি। বর্তমান লগইন আলাদাভাবে যাচাই হয়েছে।","API configuration save failed. Current login was verified separately."),color=MaterialTheme.colorScheme.error)
            }
            Text(tr("নিজের চ্যানেলে একটি করে বাস্তব পোস্ট বা একবারের schedule। পুনরাবৃত্তি ও বাণিজ্যিক লাইসেন্স এখনো চালু নয়।","One explicit real post to your own channel. Once scheduling is supported; recurring automation and commercial licensing are not enabled."))
            lastPost?.let { r -> Text(when(r.state) {
                OwnerPostState.SENT -> tr("শেষ পোস্ট: Telegram নিশ্চিত করেছে","Last post: confirmed by Telegram")
                OwnerPostState.SCHEDULED -> tr("শেষ পোস্ট: Telegram schedule গ্রহণ করেছে; এখনো প্রকাশিত নয়","Last post: Telegram accepted schedule; not yet published")
                OwnerPostState.FAILED -> tr("শেষ পোস্ট: Telegram ব্যর্থ জানিয়েছে","Last post: Telegram reported failure")
                OwnerPostState.NOT_DISPATCHED -> tr("শেষ চেষ্টা: Telegram-এ পাঠানো শুরু হয়নি; তথ্য ঠিক করে আবার চেষ্টা করুন।","Last attempt: dispatch did not start; correct the input before trying again.")
                OwnerPostState.REVIEWED_UNCERTAIN -> tr("শেষ পোস্ট: মালিক যাচাই করেছেন; ফলাফল এখনো অনিশ্চিত।","Last post: reviewed by owner; delivery remains uncertain.")
                OwnerPostState.IN_FLIGHT -> tr("শেষ পোস্ট: ফলাফল অনিশ্চিত। পুনরায় পাঠানো বন্ধ; Telegram-এ যাচাই করুন।","Last post: uncertain. Further sends blocked; inspect Telegram.")
            }) }
            lastPost?.takeIf{it.state==OwnerPostState.IN_FLIGHT}?.let { uncertain ->
                Text(tr("আগের সংযোগ বন্ধ করে পুনরায় খুলুন। Telegram-এ চ্যানেল ও Scheduled Messages পরীক্ষা করুন। আগের পোস্ট পুনরায় পাঠাবেন না।","Close and reopen the connection. Inspect the channel and Scheduled Messages in Telegram. Do not resend the previous post."),style=MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled=enabled&&journalReady,onClick={reviewTarget=uncertain;reviewConfirmed=false},modifier=Modifier.fillMaxWidth()){
                    Text(tr("অনিশ্চিত ফলাফল পর্যালোচনা","Review uncertain outcome"))
                }
            }
            reviewTarget?.let { target ->
                AlertDialog(onDismissRequest={reviewTarget=null},
                    title={Text(tr("ফলাফল পর্যালোচনা","Review delivery outcome"))},
                    text={Column {
                        Text(tr("আগের সংযোগে কাজ চললে এটি গ্রহণ করা হবে না। এই কাজ সফল বা ব্যর্থ প্রমাণ করে না, কোনো পোস্ট পাঠায় না।","This is refused in the original connection. It does not establish success or failure, and sends nothing."))
                        Text(tr("চ্যাট ID: ","Chat ID: ")+target.chatId)
                        Row {Checkbox(checked=reviewConfirmed,onCheckedChange={reviewConfirmed=it});Text(tr("আমি Telegram-এ যাচাই করেছি। পুরোনো পোস্ট আবার পাঠাব না।","I inspected Telegram and will not resend the previous post."))}
                    }},
                    confirmButton={TextButton(enabled=enabled&&reviewConfirmed,onClick={
                        reviewTarget=null
                        submit{
                            journalReady=false
                            try {lastPost=OwnerPilot.reviewUncertain(target,true);history=null}
                            finally {lastPost=OwnerPilot.lastPost();journalReady=true}
                        }
                    }){Text(tr("পর্যালোচনা রেকর্ড করুন","Record review"))}},
                    dismissButton={TextButton(onClick={reviewTarget=null}){Text(tr("ফিরুন","Back"))}})
            }
            OutlinedButton(enabled=enabled,onClick={submit{history=OwnerPilot.postHistory()}},modifier=Modifier.fillMaxWidth()){
                Text(tr("পোস্টের ইতিহাস দেখুন","View post history"))
            }
            history?.let { items ->
                Text(tr("এই স্লটের সর্বশেষ ৫০টি স্থানীয় চেষ্টা; প্রকাশের বর্তমান অবস্থা নয়।","Up to 50 local attempts in this slot; not current publication status."),style=MaterialTheme.typography.bodySmall)
                if(items.isEmpty())Text(tr("কোনো পোস্টের চেষ্টা নেই।","No post attempts."))
                for(item in items) {
                    key(item.attempt) {
                        Text(when(item.state) {
                            OwnerPostState.SENT -> tr("পাঠানো নিশ্চিত","Sent confirmed")
                            OwnerPostState.SCHEDULED -> tr("Schedule গৃহীত","Schedule accepted")
                            OwnerPostState.FAILED -> tr("Telegram ব্যর্থ জানিয়েছে","Provider reported failure")
                            OwnerPostState.NOT_DISPATCHED -> tr("পাঠানো শুরু হয়নি","Not dispatched")
                            OwnerPostState.IN_FLIGHT -> tr("ফলাফল অনিশ্চিত","Uncertain")
                            OwnerPostState.REVIEWED_UNCERTAIN -> tr("মালিক দেখেছেন; ফলাফল অনিশ্চিত","Owner reviewed; still uncertain")
                        }+" · "+item.attempt.toString().take(8))
                    }
                }
            }
            HorizontalDivider()
            Text(tr("গ্রুপ ও চ্যানেল","Groups & channels"),style=MaterialTheme.typography.titleMedium)
            Text(tr("বাস্তব পোস্ট পরীক্ষার জন্য নিজের মালিকানাধীন চ্যানেল নির্বাচন করুন। অন্য গ্রুপ/চ্যানেলের অনুমতি শুধু দেখা যাবে।","For real posting tests, select a channel you own. Other groups/channels are permission preview only."),style=MaterialTheme.typography.bodyMedium)
            OutlinedTextField(channelQuery,{channelQuery=it.take(80)},label={Text(tr("পরিচিত চ্যানেলের নাম","Known channel name"))},singleLine=true,enabled=enabled,modifier=Modifier.fillMaxWidth())
            OutlinedButton(enabled=enabled&&LiveChatRules.validSearch(channelQuery),onClick={
                val query=channelQuery
                chatSnapshot=null;checkedDestination=null
                submit{chatSnapshot=OwnerPilot.searchChannels(query)}
            },modifier=Modifier.fillMaxWidth()){Text(tr("নিজের চ্যানেল খুঁজুন","Find known channel"))}
            Text(tr("নিজের মূল চ্যাট তালিকার সর্বোচ্চ ৫০টি চ্যাট থেকে বাস্তব গ্রুপ ও চ্যানেল দেখুন। নির্দিষ্ট গন্তব্যের অনুমতি আলাদাভাবে যাচাই করুন।","Read groups and channels from up to 50 chats in your main list. Check permission for a selected destination separately."),style=MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled=enabled,onClick={
                chatSnapshot=null; checkedDestination=null
                submit{chatSnapshot=OwnerPilot.readGroups()}
            },modifier=Modifier.fillMaxWidth()){Text(tr("বাস্তব তালিকা লোড করুন","Load real chat list"))}
            val destination=checkedDestination?.takeIf{it.ownedChannel && it.assessment.content.any() && it.accountId==state.accountId}
            val row=chatSnapshot?.rows?.firstOrNull{it.id==destination?.chatId}
            if(row!=null && destination!=null) {
                HorizontalDivider()
                Text(tr("বাস্তব পোস্ট","Real post"),style=MaterialTheme.typography.titleMedium)
                Text(row.title)
                OutlinedButton(enabled=enabled,onClick={scheduledSnapshot=null;submit{history=OwnerPilot.postHistory();scheduledSnapshot=OwnerPilot.scheduledPosts(destination.chatId)}},modifier=Modifier.fillMaxWidth()){
                    Text(tr("Telegram-এর নির্ধারিত পোস্ট দেখুন","View Telegram scheduled posts"))
                }
                scheduledSnapshot?.takeIf{it.accountId==state.accountId && it.chatId==destination.chatId}?.let{snapshot->
                    if(snapshot.partial)Text(tr("সীমিত ফলাফল; সব ধরনের schedule দেখানো হয়নি।","Partial result; some schedule types may be omitted."))
                    if(snapshot.rows.isEmpty())Text(tr("এই ফলাফলে কোনো নিশ্চিত schedule নেই।","No confirmed schedules in this result."))
                    for(item in snapshot.rows) {
                        val time=java.time.Instant.ofEpochSecond(item.sendAt.toLong()).atZone(java.time.ZoneId.systemDefault())
                            .format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))
                        Text(time+" · ID "+item.messageId+if(item.repeatSeconds>0)tr(" · পুনরাবৃত্তি"," · Recurring")else "")
                        val eligible=OwnerScheduleControl.eligible(snapshot.accountId,snapshot.chatId,item,history.orEmpty(),System.currentTimeMillis()/1000L)
                        if(eligible) Row {
                            TextButton(enabled=enabled,onClick={controlTarget=item;controlCancel=false;controlTime=time;controlStatus=null}){Text(tr("সময় বদলান","Reschedule"))}
                            TextButton(enabled=enabled,onClick={controlTarget=item;controlCancel=true;controlStatus=null}){Text(tr("বাতিল করুন","Cancel schedule"))}
                        }
                    }
                    Text(tr("শুধু এই অ্যাপের রেকর্ডে থাকা নিজের চ্যানেলের একবারের schedule; অন্যগুলো Telegram-এ পরিচালনা করুন।","Only locally recorded once schedules in your owned channel; manage others in Telegram."),style=MaterialTheme.typography.bodySmall)
                }
                controlStatus?.let { status ->
                    Text(when(status){
                        ScheduleControlOutcome.UPDATED -> tr("নতুন সময় Telegram-এর তালিকায় নিশ্চিত হয়েছে।","New time confirmed in Telegram's scheduled list.")
                        ScheduleControlOutcome.CANCEL_ACKNOWLEDGED -> tr("Telegram বাতিলের অনুরোধ গ্রহণ করেছে এবং পোস্টটি schedule তালিকায় নেই। প্রকাশিত হয়েছে কি না Telegram-এ যাচাই করুন।","Telegram acknowledged cancellation and the entry is absent from its schedule list. Check Telegram for publication status.")
                        ScheduleControlOutcome.UNCONFIRMED -> tr("ফলাফল নিশ্চিত নয়। আবার কাজ করার আগে Telegram-এর তালিকা যাচাই করুন।","Outcome unconfirmed. Inspect Telegram before another action.")
                    })
                }
                controlTarget?.let { target ->
                    val newAt=if(controlCancel)null else OwnerSchedulePlanner.parseOnce(controlTime,java.time.ZoneId.systemDefault())
                    val valid=controlCancel || (newAt!=null && newAt in 1..Int.MAX_VALUE.toLong() &&
                        OwnerScheduleControl.validNewTime(target,newAt.toInt(),System.currentTimeMillis()/1000L))
                    AlertDialog(onDismissRequest={controlTarget=null},
                        title={Text(if(controlCancel)tr("নির্ধারিত পোস্ট বাতিল?","Cancel scheduled post?")else tr("পোস্টের সময় পরিবর্তন?","Change scheduled time?"))},
                        text={Column {
                            Text(row.title+" · ID "+target.messageId)
                            if(!controlCancel)OutlinedTextField(controlTime,{controlTime=it.take(16)},label={Text("YYYY-MM-DD HH:MM")},singleLine=true)
                            Text(tr("শুধু নির্বাচিত পোস্ট। ইতিমধ্যে প্রকাশিত হলে বাতিল নিশ্চিত নয়।","Only the selected post. Cancellation is not guaranteed if already published."))
                        }},
                        confirmButton={TextButton(enabled=enabled&&valid,onClick={
                            val at=if(controlCancel)null else newAt?.toInt()
                            controlTarget=null;scheduledSnapshot=null;controlStatus=ScheduleControlOutcome.UNCONFIRMED
                            submit{controlStatus=OwnerPilot.controlSchedule(destination.chatId,target,at)}
                        }){Text(tr("নিশ্চিত করুন","Confirm"))}},
                        dismissButton={TextButton(onClick={controlTarget=null}){Text(tr("ফিরুন","Back"))}})
                }
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled=enabled&&destination.assessment.content.photo,onClick={photoPicker.launch("image/*")}){Text(tr("ছবি","Photo"))}
                    TextButton(enabled=enabled&&destination.assessment.content.video,onClick={videoPicker.launch("video/mp4")}){Text(tr("ভিডিও","Video"))}
                    TextButton(enabled=enabled&&media!=null,onClick={media=null}){Text(tr("সরান","Remove"))}
                }
                media?.let{Text(if(it.kind==OwnerMediaKind.PHOTO)tr("ছবি নির্বাচিত · JPEG/PNG ≤ 10 MB","Photo selected · JPEG/PNG ≤ 10 MB")else tr("ভিডিও নির্বাচিত · H.264 MP4 ≤ 50 MB","Video selected · H.264 MP4 ≤ 50 MB"))}
                Row{Checkbox(checked=schedule,onCheckedChange={schedule=it},enabled=enabled);Text(tr("একবার নির্ধারিত সময়ে","Schedule once"))}
                if(schedule) {
                    OutlinedTextField(dateText,{dateText=it.take(16)},label={Text("YYYY-MM-DD HH:MM")},singleLine=true,enabled=enabled,modifier=Modifier.fillMaxWidth())
                    Text(tr("ফোনের স্থানীয় সময় · ৫ মিনিট থেকে ৭ দিনের মধ্যে।","Phone local time · 5 minutes to 7 days ahead."))
                    Text(tr("পরবর্তী Daily/Weekly সময় বেছে নিন (একটি schedule মাত্র)।","Choose the next daily/weekly time (one schedule only)."),style=MaterialTheme.typography.bodySmall)
                    OutlinedTextField(plannerTime,{plannerTime=it.take(5);plannerInvalid=false},label={Text("HH:MM")},singleLine=true,enabled=enabled)
                    Box {
                        TextButton(enabled=enabled,onClick={plannerOpen=true}) {
                            Text(plannerWeekday?.getDisplayName(java.time.format.TextStyle.FULL,if(bn)java.util.Locale.forLanguageTag("bn-BD")else java.util.Locale.ENGLISH)?:tr("প্রতিদিন","Daily"))
                        }
                        DropdownMenu(expanded=plannerOpen,onDismissRequest={plannerOpen=false}) {
                            DropdownMenuItem(text={Text(tr("প্রতিদিন","Daily"))},onClick={plannerWeekday=null;plannerOpen=false;plannerInvalid=false})
                            java.time.DayOfWeek.values().forEach { day ->
                                DropdownMenuItem(text={Text(day.getDisplayName(java.time.format.TextStyle.FULL,if(bn)java.util.Locale.forLanguageTag("bn-BD")else java.util.Locale.ENGLISH))},
                                    onClick={plannerWeekday=day;plannerOpen=false;plannerInvalid=false})
                            }
                        }
                    }
                    OutlinedButton(enabled=enabled,onClick={
                        val zone=java.time.ZoneId.systemDefault()
                        val next=OwnerSchedulePlanner.next(plannerTime,plannerWeekday,System.currentTimeMillis()/1000L,zone)
                        plannerInvalid=next==null
                        if(next!=null)dateText=OwnerSchedulePlanner.display(next,zone)
                    }){Text(tr("পরবর্তী সময় বসান","Fill next occurrence"))}
                    if(plannerInvalid)Text(tr("এই সময়সীমায় দ্ব্যর্থহীন বৈধ সময় পাওয়া যায়নি।","No unambiguous valid time in the allowed window."),color=MaterialTheme.colorScheme.error)
                    Text(tr("এটি calendar সহায়তা। নিজে নিশ্চিত না করলে schedule তৈরি হবে না; স্বয়ংক্রিয় repeat নয়।","Calendar assistance only. Nothing is scheduled without confirmation; no automatic repeat."),style=MaterialTheme.typography.bodySmall)
                }
                val permitted=when(media?.kind){null->destination.assessment.content.text;OwnerMediaKind.PHOTO->destination.assessment.content.photo;OwnerMediaKind.VIDEO->destination.assessment.content.video}
                val textValid=if(media==null)OwnerPostRules.validText(postText)else postText.length<=1024
                val dateValid=!schedule || (parsedDate!=null && OwnerPostRules.validSchedule(parsedDate,System.currentTimeMillis()/1000L))
                OutlinedTextField(postText,{postText=it.take(if(media==null)OwnerPostRules.MAX_TEXT else 1024)},
                    label={Text(tr("পোস্টের লেখা","Post text"))},enabled=enabled,
                    modifier=Modifier.fillMaxWidth(),minLines=3)
                Button(enabled=enabled&&journalReady&&OwnerPostRules.canStart(lastPost)&&permitted&&textValid&&dateValid,
                    onClick={confirmPost=true},modifier=Modifier.fillMaxWidth()){Text(tr("পোস্ট যাচাই ও নিশ্চিত করুন","Review and confirm post"))}
                if(confirmPost) AlertDialog(onDismissRequest={confirmPost=false},
                    title={Text(tr("বাস্তব পোস্ট পাঠাবেন?","Send a real post?"))},
                    text={Column {Text(row.title);Text(postText);Text(if(schedule)tr("নিজের চ্যানেলে নির্ধারিত সময়ে একটি পোস্টের অনুরোধ যাবে: ","One scheduled post request to your own channel: ")+dateText else tr("নিজের চ্যানেলে এখনই একটি পোস্ট যাবে।","One post will be sent now to your own channel."))}},
                    confirmButton={TextButton(onClick={
                        confirmPost=false
                        val body=postText;val id=destination.chatId;val at=parsedDate?.toInt() ?: return@TextButton;val chosen=media
                        submit{
                            journalReady=false; history=null; scheduledSnapshot=null
                            try {lastPost=OwnerPilot.postOwnedChannel(id,body,at,chosen);postText="";media=null}
                            finally {
                                lastPost=OwnerPilot.lastPost()
                                journalReady=true
                            }
                        }
                    }){Text(tr("বাস্তব পোস্ট পাঠান","Send real post"))}},
                    dismissButton={TextButton(onClick={confirmPost=false}){Text(tr("বাতিল","Cancel"))}})
            }
            chatSnapshot?.let { snapshot ->
                Text(tr("পরীক্ষিত চ্যাট: ","Chats inspected: ")+snapshot.inspected+" · "+tr("গ্রুপ/চ্যানেল: ","Groups/channels: ")+snapshot.rows.size)
                if(snapshot.partial)Text(tr("সীমিত ফলাফল; সব চ্যাট দেখানো হয়নি।","Partial result; not all chats are shown."))
                if(snapshot.rows.isEmpty())Text(tr("এই ফলাফলে কোনো গ্রুপ বা চ্যানেল নেই।","No groups or channels in this result."))
                for(row in snapshot.rows) {
                    key(row.id) {
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                Text(row.title.ifBlank{tr("নাম নেই","Untitled")},style=MaterialTheme.typography.titleMedium)
                                Text(if(row.kind==LiveChatKind.CHANNEL)tr("চ্যানেল","Channel")else tr("গ্রুপ","Group"),style=MaterialTheme.typography.labelMedium)
                                val assessment=checkedDestination?.takeIf { it.chatId==row.id && it.accountId==state.accountId }?.assessment
                                if(assessment==null) {
                                    Text(tr("পোস্টের অনুমতি যাচাই বাকি","Posting permission not checked"),style=MaterialTheme.typography.bodySmall)
                                } else {
                                    Text(when(assessment.state) {
                                        DestinationPermissionState.AVAILABLE -> tr("Telegram-এর রিপোর্টে কিছু পোস্টের অনুমতি রয়েছে","Telegram reports some posting permissions")
                                        DestinationPermissionState.DENIED -> tr("পোস্টের অনুমতি নেই","Posting permission denied")
                                        DestinationPermissionState.UNSUPPORTED -> tr("এই ধরনের চ্যাট এখনো সমর্থিত নয়","This chat type is not supported yet")
                                        DestinationPermissionState.UNKNOWN -> tr("অনুমতি নিশ্চিত করা যায়নি","Permission could not be established")
                                    },style=MaterialTheme.typography.bodyMedium)
                                    if(assessment.state==DestinationPermissionState.AVAILABLE) {
                                        val types=listOf(tr("টেক্সট","Text") to assessment.content.text,tr("ছবি","Photo") to assessment.content.photo,tr("ভিডিও","Video") to assessment.content.video)
                                        Text(types.joinToString(" · "){(name,ok)->name+": "+if(ok)tr("অনুমোদিত","Allowed")else tr("বন্ধ","Denied")})
                                        Text(tr("এটি বর্তমান permission snapshot, সফল পোস্টের নিশ্চয়তা নয়।","This is a permission snapshot, not a delivery guarantee."),style=MaterialTheme.typography.bodySmall)
                                        if(checkedDestination?.ownedChannel!=true)
                                            Text(tr("এই pilot-এ শুধু নিজের চ্যানেলে পোস্ট করা যায়।","Posting in this pilot requires your own channel."),style=MaterialTheme.typography.bodySmall)
                                    }
                                }
                                TextButton(enabled=enabled,onClick={
                                    checkedDestination=null
                                    submit { checkedDestination=OwnerPilot.inspectDestination(row.id) }
                                }){Text(tr("পোস্টের অনুমতি পরীক্ষা","Check posting permission"))}
                            }
                        }
                    }
                }
            }
            OutlinedButton(enabled=enabled,onClick={confirmLogout=true}){Text(tr("Telegram লগআউট","Telegram logout"))}
        }
        AuthStage.BLOCKED -> {
            Text(tr("সংযোগ আটকে আছে। বন্ধ করে আবার চেষ্টা করার আগে অবস্থা যাচাই করুন।","Connection blocked. Verify the state before retrying."))
            if(state.error=="DUPLICATE_IDENTITY") {
                Text(tr("এই Telegram পরিচয় অন্য স্লটে আছে অথবা এই স্লটের আগের পরিচয়ের সাথে মেলে না। নতুন সংযোগ ব্যবহার করা যাবে না।","This Telegram identity is already assigned elsewhere or differs from this slot's identity. This connection cannot be used."))
                OutlinedButton(enabled=enabled,onClick={confirmLogout=true}){Text(tr("এই সংযোগ লগআউট","Log out this connection"))}
            }
            if(OwnerPilot.canStart()) TextButton(enabled=enabled&&consent&&slots.isNotEmpty(),onClick={submit{OwnerPilot.start(context,restoreSaved)}}){Text(tr("পুনরায় সংযোগ","Reconnect"))}
        }
        AuthStage.CLOSING -> Text(tr("Telegram সংযোগ বন্ধ হওয়ার অপেক্ষায়।","Waiting for Telegram to close the connection."))
    }
    if(!OwnerPilot.canStart() && state.stage!=AuthStage.CLOSING) {
        OutlinedButton(enabled=!submitting,onClick={OwnerPilot.close()},modifier=Modifier.fillMaxWidth()){Text(tr("সংযোগ বন্ধ করুন","Close connection"))}
    }
    if(confirmLogout)AlertDialog(onDismissRequest={confirmLogout=false},title={Text(tr("Telegram থেকে লগআউট?","Log out of Telegram?"))},text={Text(tr("এতে এই client-এর Telegram session বাতিল করার অনুরোধ যাবে। আগের scheduled post বাতিল হবে এমন নিশ্চয়তা নেই।","Requests revocation of this client's Telegram session. Previously scheduled posts are not guaranteed to be cancelled."))},confirmButton={TextButton(onClick={confirmLogout=false;submit{OwnerPilot.logout()}}){Text(tr("লগআউট","Log out"))}},dismissButton={TextButton(onClick={confirmLogout=false}){Text(tr("বাতিল","Cancel"))}})
}
