package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import kotlin.coroutines.resume

/** Separate V2 private native acceptance. Owned text is separately build-gated.
 * All callbacks serialized on main; native ownership retained until actual Closed.
 * The client-signed identity is not a remote Telegram attestation. */
private object ProjectNativeOwner {
    val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    val ownership=ProjectNativeOwnership()
    var loggedOutSlots by mutableStateOf<Set<UUID>>(emptySet());private set
    var session by mutableStateOf<ProjectNativeSession?>(null);private set
    private var recovery:ProjectNativeSession?=null
    var recoverySlot by mutableStateOf<UUID?>(null);private set
    var recovering by mutableStateOf(false);private set
    var recoveryNotice by mutableStateOf("");private set
    fun discard(license:ProjectLicenseClient,slot:UUID,confirmed:Boolean){
        val target=recovery?:return
        if(!confirmed||recovering||session!=null||!ownership.idle()||!nativeCommercialIdle()||target.slot!=slot||!target.sameLicense(license)||!ProjectCandidateMode.foreground)return
        recovering=true;recoveryNotice=""
        jobs.launch {
            try{val removed=withContext(Dispatchers.IO){target.discardReviewedMedia()};recoveryNotice=if(removed)"REMOVED" else "NOT_REMOVED"}
            catch(_:Exception){recoveryNotice="NOT_REMOVED"}
            finally{recovering=false}
        }
    }
    fun start(context:Context,license:ProjectLicenseClient,slot:UUID){
        if(recovering||!projectNativeConfigured(context)||session!=null||!nativeCommercialIdle()||slot in loggedOutSlots)return
        val epoch=ProjectCandidateMode.captureForeground()?:return
        val token=ownership.acquire()?:return
        val next=ProjectNativeSession(context.applicationContext,license,slot,epoch,token)
        recovery=null;recoverySlot=null;recoveryNotice="";session=next;next.start()
    }
    fun stop(){session?.stop()}
    fun recordLogout(slot:UUID){loggedOutSlots=loggedOutSlots+slot}
    fun released(s:ProjectNativeSession,token:Long,closed:Boolean,neverCreated:Boolean){
        if(session===s&&ownership.release(token,closed,neverCreated)){
            session=null
            if(closed&&s.recoveryEligible()){recovery=s;recoverySlot=s.slot}
        }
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
    private var verifiedAccount:Long?=null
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
    fun recoveryEligible()=closeSeen&&closed&&ioCount==0&&verifiedAccount!=null&&!logoutEvidence.confirmed()
    fun sameLicense(other:ProjectLicenseClient)=license===other
    fun discardReviewedMedia():Boolean {
        // No native client can reopen while ProjectNativeOwner.recovering is true.
        check(recoveryEligible())
        return postStore(checkNotNull(verifiedAccount)).discardReviewedMedia(true,true)
    }
    fun start(){
        work {
            val v=withContext(Dispatchers.IO){license.admitNativeSlot(slot)}
            if(v==null||!live()){stop();return@work}
            vault=v;creationAttempted=true
            try{
                TdlibSession.configureLogging()
                client=Client.create({u->main.post{if(u is TdApi.UpdateAuthorizationState)update(u.authorizationState) else postUpdate(u)}},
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
            logoutEvidence.closed();closeSeen=true;closing=true;closed=true;client=null;heartbeat?.cancel();pendingTimeout?.cancel();postWatch?.done?.cancel()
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
                    gate.complete(ticket,identity=id);verifiedAccount=id;pendingTimeout?.cancel();emit()
                }
                return@launch
            }
            pendingTimeout?.cancel()
            val error=if(result is TdApi.Error)if(result.code==429)"RATE_LIMIT" else "REJECTED" else if(result is TdApi.Ok)null else "NATIVE_ERROR"
            gate.complete(ticket,error=error);emit()
            if(error=="RATE_LIMIT"||action==AuthAction.PARAMETERS&&error!=null)stop()
        }}}catch(_:Exception){stop()}
    }
    // No public search/join, recipient list, auto-repeat, background sender or retry.
    var postingBusy by mutableStateOf(false);private set
    var chatRows by mutableStateOf<List<LiveChatRow>>(emptyList());private set
    var postHistory by mutableStateOf<List<ProjectPostEntry>>(emptyList());private set
    var scheduledRows by mutableStateOf<List<OwnerScheduledRow>>(emptyList());private set
    var scheduledChat by mutableStateOf<Long?>(null);private set
    var scheduleObservations by mutableStateOf<List<ProjectScheduleObservation>>(emptyList());private set
    var postNotice by mutableStateOf("");private set
    private data class PostReceipt(val temporary:Long,val state:OwnerPostState,val message:Long)
    private class PostWatch(val chat:Long,val at:Int){
        var temporary:Long?=null
        val early=LinkedHashMap<Long,PostReceipt>()
        val done=CompletableDeferred<PostReceipt>()
        fun add(r:PostReceipt){if(temporary==r.temporary)done.complete(r)else if(temporary==null&&early.size<16)early[r.temporary]=r}
        fun match(id:Long){temporary=id;early[id]?.let{done.complete(it)};early.clear()}
    }
    private var postWatch:PostWatch?=null
    private fun postReady(id:Long)=BuildConfig.PROJECT_OWNED_TEXT_ACCEPTANCE&&live()&&state.stage==AuthStage.READY&&!state.busy&&state.accountId==id
    private fun now()=System.currentTimeMillis()/1000L
    private fun postStore(id:Long)=checkNotNull(vault).projectPostStore(id)
    private suspend fun provider(id:Long,request:TdApi.Function<*>):TdApi.Object{
        check(postReady(id));val c=checkNotNull(client)
        val response=withTimeout(15_000L){suspendCancellableCoroutine<TdApi.Object>{cont->c.send(request){r->if(cont.isActive)cont.resume(r)}}}
        check(postReady(id)&&client===c)
        if(response is TdApi.Error){if(response.code==429)stop();error("PROVIDER_REJECTED")}
        return response
    }
    private fun performPost(block:suspend (Long)->Unit){
        val id=state.accountId?:return
        if(!postReady(id)||postingBusy)return
        postingBusy=true;postNotice=""
        work{
            try{check(withContext(Dispatchers.IO){license.checkNativeIdentity(slot,id)}&&postReady(id));block(id)}
            catch(e:Exception){postNotice=if(e.message=="MEDIA_REVIEW_REQUIRED")"MEDIA_REVIEW_REQUIRED" else "UNCONFIRMED";chatRows=emptyList();postHistory=emptyList();scheduledRows=emptyList();scheduledChat=null;scheduleObservations=emptyList()}
            finally{postingBusy=false}
        }
    }
    fun loadPostHistory(){performPost{id->postHistory=withContext(Dispatchers.IO){postStore(id).history(now())}}}
    fun searchChats(query:String){
        if(!LiveChatRules.validSearch(query))return
        performPost{id->
            chatRows=emptyList();scheduledRows=emptyList();scheduledChat=null;scheduleObservations=emptyList()
            val response=provider(id,TdApi.SearchChats(query.trim(),null,LiveChatRules.LIMIT)) as? TdApi.Chats?:error("CHAT_LIST")
            val result=mutableListOf<LiveChatRow>()
            for(chatId in LiveChatRules.boundedIds(response.chatIds)){
                val chat=provider(id,TdApi.GetChat(chatId)) as? TdApi.Chat?:continue
                val type=chat.type
                val kind=when(type){is TdApi.ChatTypeBasicGroup->LiveChatKind.GROUP;is TdApi.ChatTypeSupergroup->if(type.isChannel)LiveChatKind.CHANNEL else LiveChatKind.GROUP;else->null}
                if(chat.id==chatId&&kind!=null)result.add(LiveChatRow(chatId,LiveChatRules.title(chat.title),kind))
            }
            check(postReady(id));chatRows=result.toList()
            postHistory=withContext(Dispatchers.IO){postStore(id).history(now())}
        }
    }
    /** Only the verified creator of an ordinary group or channel may dispatch.
     * No bulk destinations, member advertising, or forum topic automation. */
    private suspend fun ownedDestination(id:Long,chatId:Long):Boolean{
        val chat=provider(id,TdApi.GetChat(chatId)) as? TdApi.Chat?:return false
        if(chat.id!=chatId)return false
        when(val type=chat.type){
            is TdApi.ChatTypeBasicGroup->{
                val group=provider(id,TdApi.GetBasicGroup(type.basicGroupId)) as? TdApi.BasicGroup?:return false
                if(group.id!=type.basicGroupId||!group.isActive||group.upgradedToSupergroupId!=0L)return false
            }
            is TdApi.ChatTypeSupergroup->{
                val group=provider(id,TdApi.GetSupergroup(type.supergroupId)) as? TdApi.Supergroup?:return false
                if(group.id!=type.supergroupId||group.isChannel!=type.isChannel||group.isForum||group.isDirectMessagesGroup||group.isBroadcastGroup||group.paidMessageStarCount!=0L||group.restrictionInfo!=null)return false
            }
            else->return false
        }
        val member=provider(id,TdApi.GetChatMember(chatId,TdApi.MessageSenderUser(id))) as? TdApi.ChatMember?:return false
        return (member.memberId as? TdApi.MessageSenderUser)?.userId==id&&(member.status as? TdApi.ChatMemberStatusCreator)?.isMember==true
    }
    private suspend fun scheduled(id:Long,chat:Long):OwnerScheduledSnapshot{
        val result=provider(id,TdApi.GetChatScheduledMessages(chat)) as? TdApi.Messages?:error("SCHEDULE_LIST")
        val rows=result.messages.filterNotNull().filter{it.chatId==chat&&it.isOutgoing&&it.sendingState==null&&it.id!=0L}.mapNotNull{m->
            (m.schedulingState as? TdApi.MessageSchedulingStateSendAtDate)?.let{if(it.sendDate>0&&it.repeatPeriod>=0)OwnerScheduledRow(m.id,it.sendDate,it.repeatPeriod)else null}
        }.distinctBy{it.messageId}.take(50)
        return OwnerScheduledSnapshot(id,chat,rows,result.totalCount!=rows.size||result.messages.size!=rows.size)
    }
    private fun matches(m:TdApi.Message,chat:Long,at:Int):Boolean{
        val s=m.schedulingState
        return m.chatId==chat&&m.isOutgoing&&m.id!=0L&&m.topicId !is TdApi.MessageTopicForum&&
            (if(at==0)s==null else s is TdApi.MessageSchedulingStateSendAtDate&&s.sendDate==at&&s.repeatPeriod==0)
    }
    private fun postUpdate(u:TdApi.Object){
        val w=postWatch?:return
        when(u){
            is TdApi.UpdateMessageSendSucceeded->if(matches(u.message,w.chat,w.at)&&u.message.sendingState==null)w.add(PostReceipt(u.oldMessageId,CommercialTextRules.receiptState(w.at),u.message.id))
            is TdApi.UpdateMessageSendFailed->if(matches(u.message,w.chat,w.at))w.add(PostReceipt(u.oldMessageId,OwnerPostState.FAILED,0))
        }
    }
    fun postContent(chat:Long,text:String,at:Int,media:OwnerMediaInput?,confirmed:Boolean){
        val op=ProjectMediaRules.operation(media?.kind,at)
        if(!confirmed||chatRows.none{it.id==chat}||!CommercialContentRules.valid(text,op,at,now())|| (media!=null&&media.uri.scheme!="content"))return
        performPost{id->
            scheduledRows=emptyList();scheduledChat=null;scheduleObservations=emptyList()
            check(ownedDestination(id,chat))
            if(at>0)check(OwnerScheduleControl.noTimeConflict(scheduled(id,chat),null,at))
            check(CommercialContentRules.valid(text,op,at,now()))
            val store=withContext(Dispatchers.IO){postStore(id)}
            val directory=if(media==null)null else withContext(Dispatchers.IO){
                val dir=checkNotNull(vault).projectMediaDirectory(id)
                store.history(now())
                if(dir.exists()){
                    check(java.nio.file.Files.isDirectory(dir.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    check(ProjectMediaRules.canStage(checkNotNull(dir.list()).toList())){"MEDIA_REVIEW_REQUIRED"}
                }
                dir
            }
            val record=withContext(NonCancellable+Dispatchers.IO){store.begin(chat,at,now())}
            var invoked=false
            var staged:Pair<java.io.File,TdApi.InputMessageContent>?=null
            val w=PostWatch(chat,at);postWatch=w
            try{
                if(media!=null)staged=withContext(Dispatchers.IO){
                    val io=currentCoroutineContext()
                    OwnerMediaStage.prepareIn(context,checkNotNull(directory),record.attempt,media,text){
                        io.ensureActive();check(ProjectCandidateMode.validForeground(epoch))
                    }
                }
                check(ownedDestination(id,chat))
                if(at>0)check(OwnerScheduleControl.noTimeConflict(scheduled(id,chat),null,at))
                check(withContext(Dispatchers.IO){license.authorizeOperation(slot,id,op)})
                check(postReady(id)&&CommercialContentRules.valid(text,op,at,now()))
                val opts=TdApi.MessageSendOptions().apply{disableNotification=true;allowPaidBroadcast=false;paidMessageStarCount=0;onlyPreview=false;if(at>0)schedulingState=TdApi.MessageSchedulingStateSendAtDate(at,0)}
                val content=staged?.second?:TdApi.InputMessageText(TdApi.FormattedText(text,emptyArray<TdApi.TextEntity>()),TdApi.LinkPreviewOptions(true,"",false,false,false),false)
                invoked=true
                val m=provider(id,TdApi.SendMessage(chat,null,null,opts,null,content)) as? TdApi.Message?:error("UNCONFIRMED")
                check(matches(m,chat,at))
                val receipt=when(m.sendingState){
                    null->PostReceipt(m.id,CommercialTextRules.receiptState(at),m.id)
                    is TdApi.MessageSendingStateFailed->PostReceipt(m.id,OwnerPostState.FAILED,0)
                    is TdApi.MessageSendingStatePending->{w.match(m.id);withTimeout(if(media==null)45_000L else 180_000L){w.done.await()}}
                    else->error("UNCONFIRMED")
                }
                check(postReady(id))
                withContext(NonCancellable+Dispatchers.IO){
                    store.finish(record.attempt,receipt.state,receipt.message,now())
                    staged?.first?.delete()
                }
                postNotice=receipt.state.name
            }catch(e:Exception){
                if(!invoked)withContext(NonCancellable+Dispatchers.IO){
                    store.finish(record.attempt,OwnerPostState.NOT_DISPATCHED,0,now())
                    if(media!=null&&directory!=null)java.io.File(directory,ProjectMediaRules.fileName(record.attempt,media.kind)).delete()
                }
                throw e
            }finally{postWatch=null}
            postHistory=withContext(Dispatchers.IO){store.history(now())}
        }
    }
    fun loadSchedules(chat:Long){
        if(chatRows.none{it.id==chat})return
        performPost{id->
            scheduledRows=emptyList();scheduledChat=null;scheduleObservations=emptyList()
            check(ownedDestination(id,chat))
            val snapshot=scheduled(id,chat)
            val history=withContext(Dispatchers.IO){postStore(id).history(now())};postHistory=history
            scheduleObservations=ProjectPostLedger.observeSchedules(history,id,chat,snapshot)
            val matched=scheduleObservations.filter{it.status==ProjectScheduleStatus.MATCHED}.map{it.attempt}.toSet()
            val receipts=history.filter{it.record.attempt in matched}.map{it.record}
            scheduledRows=snapshot.rows.filter{OwnerScheduleControl.eligible(id,chat,it,receipts,now())&&receipts.any{r->r.chatId==chat&&r.messageId==it.messageId&&r.scheduledAt==it.sendAt}}
            scheduledChat=chat
            postNotice=if(snapshot.partial)"SCHEDULE_READBACK_PARTIAL" else "SCHEDULE_READBACK"
        }
    }
    fun controlSchedule(chat:Long,row:OwnerScheduledRow,newAt:Int?,confirmed:Boolean){
        if(!confirmed||scheduledChat!=chat||row !in scheduledRows)return
        performPost{id->
            scheduledRows=emptyList();scheduledChat=null;scheduleObservations=emptyList()
            val store=withContext(Dispatchers.IO){postStore(id)}
            val entries=withContext(Dispatchers.IO){store.history(now())}
            val receipts=entries.filterNot{it.cancelled}.map{it.record}
            check(entries.none{it.record.state==OwnerPostState.IN_FLIGHT}&&OwnerScheduleControl.eligible(id,chat,row,receipts,now()))
            check(receipts.any{it.chatId==chat&&it.messageId==row.messageId&&it.scheduledAt==row.sendAt})
            check(newAt==null||OwnerScheduleControl.validNewTime(row,newAt,now()))
            check(ownedDestination(id,chat))
            val before=scheduled(id,chat);check(!before.partial&&row in before.rows)
            check(newAt==null||OwnerScheduleControl.noTimeConflict(before,row.messageId,newAt))
            val msg=provider(id,TdApi.GetMessage(chat,row.messageId)) as? TdApi.Message?:error("SCHEDULE_CHANGED")
            check(msg.id==row.messageId&&matches(msg,chat,row.sendAt)&&msg.sendingState==null&&msg.mediaAlbumId==0L&&msg.forwardInfo==null&&msg.paidMessageStarCount==0L)
            val props=provider(id,TdApi.GetMessageProperties(chat,row.messageId)) as? TdApi.MessageProperties?:error("SCHEDULE_PROPERTIES")
            check(if(newAt==null)props.canBeDeletedForAllUsers else props.canEditSchedulingState)
            val operation=when(msg.content){
                is TdApi.MessageText->CommercialOperation.ONCE_TEXT
                is TdApi.MessagePhoto->CommercialOperation.ONCE_PHOTO
                is TdApi.MessageVideo->CommercialOperation.ONCE_VIDEO
                else->error("CONTENT_UNSUPPORTED")
            }
            check(withContext(Dispatchers.IO){license.authorizeOperation(slot,id,operation)})
            val actionAt=now();check(OwnerScheduleControl.eligible(id,chat,row,receipts,actionAt)&& (newAt==null||OwnerScheduleControl.validNewTime(row,newAt,actionAt)))
            val command=if(newAt==null)TdApi.DeleteMessages(chat,longArrayOf(row.messageId),true) else TdApi.EditMessageSchedulingState(chat,row.messageId,TdApi.MessageSchedulingStateSendAtDate(newAt,0))
            check(provider(id,command) is TdApi.Ok)
            val after=scheduled(id,chat)
            val outcome=OwnerScheduleControl.outcome(id,chat,row,newAt,after)
            check(outcome!=ScheduleControlOutcome.UNCONFIRMED&&row.sendAt.toLong()-now()>=300L)
            withContext(NonCancellable+Dispatchers.IO){store.changeSchedule(chat,row,newAt,actionAt,outcome)}
            postHistory=withContext(Dispatchers.IO){store.history(now())};postNotice=outcome.name
        }
    }
    fun reviewPost(id:UUID,confirmed:Boolean){
        if(!confirmed||postHistory.none{it.record.attempt==id&&it.record.state==OwnerPostState.IN_FLIGHT})return
        performPost{account->val store=withContext(Dispatchers.IO){postStore(account)};withContext(Dispatchers.IO){store.review(id,true,now())};postHistory=withContext(Dispatchers.IO){store.history(now())}}
    }
    fun armReview(time:java.time.LocalTime,weekly:Boolean,bn:Boolean){
        performPost{id->
            check(withContext(Dispatchers.IO){license.authorizeReview(slot,id,weekly)}&&postReady(id))
            val zone=java.time.ZoneId.systemDefault();val start=now()
            val weekday=if(weekly)java.time.Instant.ofEpochSecond(start).atZone(zone).dayOfWeek else null
            val plan=ProjectReviewPlan(time,weekday,zone,start,start+30L*86400)
            check(ProjectReviewJobs.arm(context,plan,bn));postNotice="REVIEW_ARMED"
        }
    }
    fun logout(){
        if(!live()||state.stage!=AuthStage.READY||state.busy||postingBusy)return
        val active=client?:return
        ProjectReviewJobs.cancel(context)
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
        closing=true;ProjectNativeOwner.ownership.stop(token);heartbeat?.cancel();pendingTimeout?.cancel();postWatch?.done?.cancel()
        gate.update(AuthStage.CLOSING);emit()
        if(!creationAttempted){releaseIfSafe();return}
        closeDeadline=ProjectNativeOwner.jobs.launch{delay(60_000);if(!closeSeen){gate.closeWaitExpired();emit()}}
        if(sendClose)try{client?.send(TdApi.Close()){} }catch(_:Exception){gate.closeWaitExpired();emit()}
    }
}
internal fun projectNativeIdle()=ProjectNativeOwner.session==null&&ProjectNativeOwner.ownership.idle()&&!ProjectNativeOwner.recovering
internal fun projectNativeStop()=ProjectNativeOwner.stop()
internal fun projectNativeLogoutConfirmed(slot:UUID)=slot in ProjectNativeOwner.loggedOutSlots
@Composable internal fun ProjectNativeLoginPanel(bn:Boolean,license:ProjectLicenseClient,slots:List<String>,enabled:Boolean){
    val c=LocalContext.current
    if(!projectNativeConfigured(c))return
    val session=ProjectNativeOwner.session
    fun tr(a:String,b:String)=if(bn)a else b
    var selectedSlot by remember(license){mutableStateOf<String?>(null)}
    var picked by remember(license){mutableStateOf<OwnerMediaInput?>(null)}
    var pickerSlot by remember(license){mutableStateOf<String?>(null)}
    val photoPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        val target=pickerSlot;pickerSlot=null
        if(target!=null&&session==null&&uri?.scheme=="content"){selectedSlot=target;picked=OwnerMediaInput(uri,OwnerMediaKind.PHOTO)}
    }
    val videoPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        val target=pickerSlot;pickerSlot=null
        if(target!=null&&session==null&&uri?.scheme=="content"){selectedSlot=target;picked=OwnerMediaInput(uri,OwnerMediaKind.VIDEO)}
    }
    Text(tr("Telegram অ্যাকাউন্ট","Telegram accounts"),style=MaterialTheme.typography.titleMedium)
    if(session==null){
        var discardSlot by remember(license){mutableStateOf<UUID?>(null)}
        val recoverySlot=ProjectNativeOwner.recoverySlot
        if(recoverySlot!=null&&recoverySlot.toString() in slots){
            OutlinedButton(enabled=enabled&&projectNativeIdle(),onClick={discardSlot=recoverySlot}){Text(tr("পর্যালোচিত মিডিয়ার লোকাল কপি সরান","Discard reviewed local media copy"))}
            if(ProjectNativeOwner.recoveryNotice.isNotEmpty())Text(if(ProjectNativeOwner.recoveryNotice=="REMOVED")tr("লোকাল কপি সরানো হয়েছে; ডেলিভারি অনিশ্চিত।","Local copy removed; delivery remains unconfirmed.")else tr("কোনো কপি সরানো নিশ্চিত নয়।","No removal confirmed."))
        }
        discardSlot?.let{target->AlertDialog(onDismissRequest={discardSlot=null},title={Text(tr("লোকাল মিডিয়া সরাবেন?","Discard local media?"))},text={Text(tr("Telegram-এ নিজে ফলাফল ও অপেক্ষমাণ আপলোড যাচাই করুন। ফাইল সরালে অসম্পূর্ণ আপলোড ব্যর্থ হতে পারে। এটি পোস্ট বাতিল বা ডেলিভারির প্রমাণ নয়; আবার পাঠানো হবে না।","Check Telegram for the result and any pending upload first. Removing this copy can break an unfinished upload. It neither cancels nor proves delivery; nothing is resent."))},confirmButton={TextButton(onClick={discardSlot=null;ProjectNativeOwner.discard(license,target,true)}){Text(tr("লোকাল কপি সরান","Discard copy"))}},dismissButton={TextButton(onClick={discardSlot=null}){Text(tr("ফিরে যান","Back"))}})}
        for(slot in slots.filterNot{projectNativeLogoutConfirmed(UUID.fromString(it))}){
            OutlinedCard(Modifier.fillMaxWidth()){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text(tr("অ্যাকাউন্ট স্লট","Account slot")+" · "+slot.take(8))
                    if(BuildConfig.PROJECT_OWNED_TEXT_ACCEPTANCE){
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            TextButton(enabled=enabled&&projectNativeIdle(),onClick={pickerSlot=slot;picked=null;photoPicker.launch("image/*")}){Text(tr("ছবি বাছুন","Pick photo"))}
                            TextButton(enabled=enabled&&projectNativeIdle(),onClick={pickerSlot=slot;picked=null;videoPicker.launch("video/mp4")}){Text(tr("ভিডিও বাছুন","Pick video"))}
                        }
                        if(selectedSlot==slot&&picked!=null){
                            Text(tr("মিডিয়া নির্বাচিত","Media selected"))
                            TextButton(onClick={picked=null;selectedSlot=null}){Text(tr("সরান","Remove"))}
                        }
                    }
                    Button(enabled=enabled&&projectNativeIdle(),onClick={if(selectedSlot!=slot){picked=null;selectedSlot=null};ProjectNativeOwner.start(c,license,UUID.fromString(slot))},modifier=Modifier.fillMaxWidth()){Text(tr("সংযোগ করুন","Connect"))}
                }
            }
        }
    }else{
        val s=session.state
        var input by remember(session,s.stage,ProjectCandidateMode.foreground){mutableStateOf("")}
        Text(s.stage.name)
        if(s.stage in setOf(AuthStage.PHONE,AuthStage.CODE,AuthStage.PASSWORD)){
            OutlinedTextField(input,{input=it.take(256)},singleLine=true,visualTransformation=PasswordVisualTransformation(),enabled=ProjectCandidateMode.foreground&&!s.busy,label={Text(tr("লগইন তথ্য","Login input"))})
            Button(enabled=ProjectCandidateMode.foreground&&!s.busy&&input.isNotEmpty(),onClick={val value=input;input="";session.submit(value)}){Text(tr("যাচাই","Verify"))}
        }
        if(s.stage==AuthStage.READY){
            Text(tr("পরিচয় যাচাই হয়েছে।","Identity verified."))
            if(BuildConfig.PROJECT_OWNED_TEXT_ACCEPTANCE)ProjectOwnedTextPanel(session,bn,picked?.takeIf{ProjectMediaRules.selectedFor(session.slot.toString(),selectedSlot,it.uri.scheme)}){picked=null;selectedSlot=null} else Text(tr("পোস্টিং বন্ধ।","Posting locked."))
            var confirmLogout by remember(session){mutableStateOf(false)}
            OutlinedButton(enabled=!s.busy&&!session.postingBusy&&ProjectCandidateMode.foreground,onClick={confirmLogout=true}){Text(tr("Telegram লগআউট","Log out of Telegram"))}
            if(confirmLogout)AlertDialog(onDismissRequest={confirmLogout=false},title={Text(tr("লগআউট করবেন?","Log out?"))},text={Text(tr("স্লট স্বয়ংক্রিয়ভাবে মুক্ত হবে না।","The slot will not be automatically released."))},confirmButton={TextButton(onClick={confirmLogout=false;picked=null;selectedSlot=null;session.logout()}){Text(tr("লগআউট","Log out"))}},dismissButton={TextButton(onClick={confirmLogout=false}){Text(tr("বাতিল","Cancel"))}})
        }
        OutlinedButton(onClick={input="";session.stop()}){Text(tr("সংযোগ বন্ধ","Disconnect"))}
        if(s.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable private fun ProjectOwnedTextPanel(session:ProjectNativeSession,bn:Boolean,media:OwnerMediaInput?,clearMedia:()->Unit){
    fun tr(a:String,b:String)=if(bn)a else b
    var query by remember(session){mutableStateOf("")}
    var selected by remember(session){mutableStateOf<Long?>(null)}
    var body by remember(session){mutableStateOf("")}
    var schedule by remember(session){mutableStateOf(false)}
    var minutes by remember(session){mutableStateOf("60")}
    var confirm by remember(session){mutableStateOf(false)}
    var review by remember(session){mutableStateOf<UUID?>(null)}
    var change by remember(session){mutableStateOf<Pair<OwnerScheduledRow,Boolean>?>(null)}
    var editMinutes by remember(session){mutableStateOf("60")}
    val context=LocalContext.current
    var reviewTime by remember(session){mutableStateOf("18:00")}
    var weekly by remember(session){mutableStateOf(false)}
    val notifyPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){}
    LaunchedEffect(session.postNotice){if(session.postNotice in setOf("SENT","SCHEDULED")){body="";clearMedia()}}
    val enabled=ProjectCandidateMode.foreground&&!session.postingBusy
    val pending=session.postHistory.any{it.record.state==OwnerPostState.IN_FLIGHT}
    Text(tr("নিজস্ব গ্রুপ ও চ্যানেল","Owned groups and channels"),style=MaterialTheme.typography.titleMedium)
    Text(tr("একবারে একটি পোস্ট। মালিকানা যাচাই হবে; স্বয়ংক্রিয় পুনরাবৃত্তি বন্ধ।","One explicit post at a time. Creator ownership is checked; automatic repeats disabled."))
    OutlinedTextField(query,{query=it.take(80);selected=null},label={Text(tr("নিজের চ্যাট খুঁজুন","Search your chats"))},enabled=enabled,singleLine=true)
    OutlinedButton(enabled=enabled&&LiveChatRules.validSearch(query),onClick={selected=null;session.searchChats(query)}){Text(tr("খুঁজুন","Search"))}
    session.chatRows.forEach{row->
        OutlinedButton(enabled=enabled,onClick={selected=row.id;body=""},modifier=Modifier.fillMaxWidth()){
            Text((if(selected==row.id)"✓ " else "")+row.title+(if(row.kind==LiveChatKind.GROUP)tr(" · গ্রুপ"," · group")else tr(" · চ্যানেল"," · channel")))
        }
    }
    val chat=selected?.takeIf{id->session.chatRows.any{it.id==id}}
    if(chat!=null){
        if(media!=null){
            Text(if(media.kind==OwnerMediaKind.PHOTO)tr("ছবি সংযুক্ত","Photo attached")else tr("ভিডিও সংযুক্ত","Video attached"))
            TextButton(enabled=enabled,onClick=clearMedia){Text(tr("মিডিয়া সরান","Remove media"))}
        }
        OutlinedTextField(body,{body=it.take(if(media==null)4096 else 1024)},label={Text(if(media==null)tr("পোস্ট","Post")else tr("ক্যাপশন","Caption"))},enabled=enabled&&!pending)
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){Switch(schedule,{schedule=it},enabled=enabled);Text(tr("একবার শিডিউল","Schedule once"))}
        if(schedule)OutlinedTextField(minutes,{minutes=it.filter(Char::isDigit).take(5)},label={Text(tr("কত মিনিট পরে (৫–১০০৮০)","Minutes from now (5–10080)"))},singleLine=true,enabled=enabled)
        val delay=minutes.toIntOrNull()
        Button(enabled=enabled&&!pending&&(if(media==null)OwnerPostRules.validText(body)else body.length<=OwnerMediaRules.CAPTION_MAX&&!body.contains('\u0000'))&&(!schedule||(delay!=null&&delay in 5..10080)),onClick={confirm=true}){Text(tr("পোস্ট যাচাই","Review post"))}
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text(tr("পোস্ট নিশ্চিত করুন","Confirm post"))},text={Text((session.chatRows.firstOrNull{it.id==chat}?.title?:"")+"\n\n"+tr("শুধু নিজের যাচাইকৃত গ্রুপ বা চ্যানেলে এই একটি পোস্ট পাঠানো হবে। লাইসেন্স বন্ধ হলেও Telegram-এ গৃহীত শিডিউল থেকে যেতে পারে।","Only this single post to your verified owned group or channel. Telegram may retain accepted schedules after license revocation."))},confirmButton={TextButton(onClick={confirm=false;val at=if(schedule)(System.currentTimeMillis()/1000L+(delay?:0)*60L).takeIf{it<=Int.MAX_VALUE}?.toInt()?:-1 else 0;session.postContent(chat,body,at,media,true)}){Text(tr("নিশ্চিত","Confirm"))}},dismissButton={TextButton(onClick={confirm=false}){Text(tr("বাতিল","Cancel"))}})
    }
    if(chat!=null){
        OutlinedButton(enabled=enabled,onClick={session.loadSchedules(chat)}){Text(tr("নিজের শিডিউল দেখুন","View app schedules"))}
        if(session.scheduledChat==chat){
            session.scheduleObservations.filter{it.status!=ProjectScheduleStatus.MATCHED}.forEach{obs->
                val expected=java.time.Instant.ofEpochSecond(obs.expectedAt.toLong()).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString()
                val actual=obs.observedAt?.let{java.time.Instant.ofEpochSecond(it.toLong()).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString()}
                OutlinedCard(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp)){
                        Text(when(obs.status){
                            ProjectScheduleStatus.CHANGED->tr("Telegram শিডিউল বদলেছে","Telegram schedule differs")
                            ProjectScheduleStatus.MISSING->tr("Telegram তালিকায় নেই","Not in Telegram schedule list")
                            else->tr("শিডিউল যাচাই অসম্পূর্ণ","Schedule readback incomplete")
                        },style=MaterialTheme.typography.titleSmall)
                        Text(tr("লোকাল রসিদ: ","Local receipt: ")+expected)
                        if(actual!=null)Text(tr("Telegram-এ দেখা সময়: ","Observed Telegram time: ")+actual)
                        Text(tr("এটি ডেলিভারি বা বাতিলের প্রমাণ নয়। Telegram-এ যাচাই করুন।","This does not prove delivery or cancellation. Review in Telegram."),style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if(session.scheduledChat==chat&&session.scheduledRows.isNotEmpty())OutlinedTextField(editMinutes,{editMinutes=it.filter(Char::isDigit).take(5)},label={Text(tr("নতুন সময়: কত মিনিট পরে","New time: minutes from now"))},singleLine=true,enabled=enabled)
        if(session.scheduledChat==chat)session.scheduledRows.forEach{row->
            Text(java.time.Instant.ofEpochSecond(row.sendAt.toLong()).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString())
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(enabled=enabled&&(editMinutes.toIntOrNull()?.let{it in 5..10080}==true),onClick={change=row to true}){Text(tr("সময় বদলান","Edit time"))}
                OutlinedButton(enabled=enabled,onClick={change=row to false}){Text(tr("বাতিল করুন","Cancel schedule"))}
            }
        }
        change?.let{(row,edit)->AlertDialog(onDismissRequest={change=null},title={Text(tr("শিডিউল পরিবর্তন নিশ্চিত করুন","Confirm schedule change"))},text={Text(if(edit)tr("নতুন সময় হবে দেওয়া মিনিট পরে।","New time is the entered minutes from now.")else tr("শুধু এই শিডিউলটি বাতিল করার অনুরোধ।","Cancel only this scheduled post."))},confirmButton={TextButton(onClick={change=null;val newAt=if(edit)(System.currentTimeMillis()/1000L+(editMinutes.toIntOrNull()?:0)*60L).takeIf{it<=Int.MAX_VALUE}?.toInt()?:-1 else null;session.controlSchedule(chat,row,newAt,true)}){Text(tr("নিশ্চিত","Confirm"))}},dismissButton={TextButton(onClick={change=null}){Text(tr("ফিরে যান","Back"))}})}
    }
    HorizontalDivider()
    Text(tr("স্থানীয় পর্যালোচনা ক্যালেন্ডার","Local review calendar"),style=MaterialTheme.typography.titleMedium)
    Text(tr("৩০ দিনের দৈনিক/সাপ্তাহিক রিমাইন্ডার। নিজে অনুমোদন না করলে কোনো পোস্ট যাবে না।","30-day daily/weekly reminder. No post is sent without your explicit action."))
    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){Switch(weekly,{weekly=it},enabled=enabled);Text(if(weekly)tr("সাপ্তাহিক (আজকের বার)","Weekly (today's weekday)")else tr("দৈনিক","Daily"))}
    OutlinedTextField(reviewTime,{reviewTime=it.take(5)},singleLine=true,label={Text(tr("স্থানীয় সময় (HH:mm)","Local time (HH:mm)"))},enabled=enabled)
    if(android.os.Build.VERSION.SDK_INT>=33&&!ProjectReviewJobs.canNotify(context))TextButton(enabled=enabled,onClick={notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)}){Text(tr("নোটিফিকেশন অনুমতি","Notification permission"))}
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedButton(enabled=enabled&&ProjectReviewRules.parseTime(reviewTime)!=null,onClick={ProjectReviewRules.parseTime(reviewTime)?.let{session.armReview(it,weekly,bn)}}){Text(tr("চালু করুন","Arm reminder"))}
        TextButton(onClick={ProjectReviewJobs.cancel(context)}){Text(tr("বন্ধ করুন","Stop reminder"))}
    }
    HorizontalDivider()
    OutlinedButton(enabled=enabled,onClick={session.loadPostHistory()}){Text(tr("পোস্ট হিস্ট্রি","Post history"))}
    if(session.postNotice.isNotEmpty())Text(when(session.postNotice){
        "MEDIA_REVIEW_REQUIRED"->tr("আগের মিডিয়া অনিশ্চিত। নতুন মিডিয়া পাঠানো বন্ধ আছে।","Previous media is unresolved. New media sending is blocked.")
        "SCHEDULE_READBACK_PARTIAL"->tr("Telegram-এর পূর্ণ তালিকা পাওয়া যায়নি। পরিবর্তন বন্ধ।","Telegram schedule list incomplete. Editing disabled.")
        "SCHEDULE_READBACK"->tr("শিডিউল রসিদ ও Telegram তালিকা তুলনা করা হয়েছে।","Schedule receipts compared with Telegram list.")
        "REVIEW_ARMED"->tr("স্থানীয় রিমাইন্ডার চালু হয়েছে।","Local reminder armed.")
        "UNCONFIRMED"->tr("অনুরোধ নিশ্চিত নয়। হিস্ট্রি ও Telegram যাচাই করুন।","Request unconfirmed. Check history and Telegram.")
        else->session.postNotice
    })
    session.postHistory.take(50).forEach{entry->
        Text((if(entry.cancelled)tr("বাতিল নিশ্চিত","Cancel acknowledged")else when(entry.record.state){
            OwnerPostState.SENT->tr("পাঠানো নিশ্চিত","Send confirmed")
            OwnerPostState.SCHEDULED->tr("শিডিউল গৃহীত","Schedule accepted")
            OwnerPostState.FAILED->tr("পাঠানো ব্যর্থ","Send failed")
            OwnerPostState.NOT_DISPATCHED->tr("পাঠানো শুরু হয়নি","Not dispatched")
            OwnerPostState.IN_FLIGHT->tr("ফলাফল অনিশ্চিত","Unconfirmed")
            OwnerPostState.REVIEWED_UNCERTAIN->tr("পর্যালোচিত, ডেলিভারি অনিশ্চিত","Reviewed, delivery unconfirmed")
        })+" · "+java.time.Instant.ofEpochSecond(entry.createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString(),style=MaterialTheme.typography.bodySmall)
        if(entry.record.state==OwnerPostState.IN_FLIGHT)OutlinedButton(enabled=enabled,onClick={review=entry.record.attempt}){Text(tr("অনিশ্চিত পোস্ট পর্যালোচনা","Review uncertain post"))}
    }
    review?.let{id->AlertDialog(onDismissRequest={review=null},title={Text(tr("Telegram-এ নিজে যাচাই করুন","Check Telegram manually"))},text={Text(tr("এটি ডেলিভারির প্রমাণ নয়। স্বয়ংক্রিয়ভাবে আবার পাঠানো হবে না।","This is not delivery evidence. Nothing is retried automatically."))},confirmButton={TextButton(onClick={review=null;session.reviewPost(id,true)}){Text(tr("পর্যালোচনা করেছি","I reviewed"))}},dismissButton={TextButton(onClick={review=null}){Text(tr("বাতিল","Cancel"))}})}
    if(session.postingBusy)LinearProgressIndicator(Modifier.fillMaxWidth())
}
