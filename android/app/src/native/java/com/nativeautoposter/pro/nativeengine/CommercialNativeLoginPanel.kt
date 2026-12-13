package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

/** Login-only commercial adapter. One native client per process, quarantine on
 * ambiguous creation/closure. Only direct explicit user authentication.
 * No owner catalog, public discovery, bulk sending, auto resend, or background login.
 * Single owned-channel text path is separately release-locked. */
private class CommercialNativeSession(
    private val context:Context,val scope:AccountScope,private val config:SavedApiConfig,
    private val publish:(AuthSnapshot)->Unit,private val released:(CommercialLogoutProof?)->Unit
){
    private val main=Handler(Looper.getMainLooper())
    private val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val gate=AuthGate()
    private val logoutTracker=CommercialLogoutTracker(scope)
    private val vault=NativeVault(context,scope)
    private var client:Client?=null
    private var stopping=false
    private var closed=false
    private var parameterStarted=false
    private val journal=OwnerPostJournal(context,scope.slot)
    var channelRows by mutableStateOf<List<LiveChatRow>>(emptyList());private set
    var destination by mutableStateOf<LiveDestinationPermission?>(null);private set
    var forumTopics by mutableStateOf<List<OwnedForumTopic>>(emptyList());private set
    var lastRecord by mutableStateOf<OwnerPostRecord?>(null);private set
    var history by mutableStateOf<List<OwnerPostRecord>>(emptyList());private set
    var scheduledSnapshot by mutableStateOf<OwnerScheduledSnapshot?>(null);private set
    var scheduleOutcome by mutableStateOf<ScheduleControlOutcome?>(null);private set
    var duplicateDraft by mutableStateOf<String?>(null);private set
    var calendarDraft by mutableStateOf<HybridDraft?>(null);private set
    var calendarLoaded by mutableStateOf(false);private set
    fun loadCalendarDraft(){
        perform { account->
            calendarLoaded=false;calendarDraft=null
            val draft=withContext(Dispatchers.IO){HybridDraftStore(context,scope,account).load()}
            check(ready(account));calendarDraft=draft;calendarLoaded=true
        }
    }
    /** Only saves disabled calendar metadata; never enqueues or sends. */
    fun saveCalendarDraft(chat:Long,weekly:Boolean,date:String,end:String,expected:HybridDraft?){
        if(!calendarLoaded||calendarDraft!=expected||destination?.chatId!=chat)return
        perform { account->
            val zone=java.time.ZoneId.systemDefault()
            val now=System.currentTimeMillis()/1000L
            val at=OwnerSchedulePlanner.parseOnce(date,zone)?:error("DATE")
            val until=OwnerSchedulePlanner.parseOnce(end,zone)?:error("DATE")
            check(OwnerPostRules.validSchedule(at,now)&&until>=at&&until-now<=30L*86400L)
            val row=channelRows.firstOrNull{it.id==chat}?:error("CHAT")
            val permission=if(row.kind==LiveChatKind.GROUP)inspectGroup(account,chat)else freshOwnership(account,chat)
            check(permission.assessment.state==DestinationPermissionState.AVAILABLE)
            val local=java.time.Instant.ofEpochSecond(at).atZone(zone)
            val prior=expected?.plan
            val editing=expected!=null&&expected.state!=HybridDraftState.CANCELLED
            check(!editing||prior?.chatId==chat)
            val plan=HybridPlan(if(editing)checkNotNull(prior).id else java.util.UUID.randomUUID(),scope,account,chat,
                if(weekly)HybridCadence.WEEKLY else HybridCadence.DAILY,if(weekly)local.dayOfWeek else null,
                local.toLocalTime(),zone,if(prior==null)1L else Math.addExact(prior.revision,1L),false,until,at)
            val draft=when{
                expected==null->HybridDraftRules.create(plan)
                editing->HybridDraftRules.edit(expected,expected.plan.revision,plan)
                else->HybridDraftRules.startNew(expected,expected.plan.revision,plan)
            }
            check(ready(account))
            withContext(NonCancellable+Dispatchers.IO){HybridDraftStore(context,scope,account).replace(expected,draft)}
            expected?.let{CalendarReviewJobs.cancelMatching(context,it)}
            check(ready(account));calendarDraft=draft;calendarLoaded=true
        }
    }
    fun changeCalendarDraft(expected:HybridDraft,state:HybridDraftState){
        if(!calendarLoaded||calendarDraft!=expected)return
        perform { account->
            val next=HybridDraftRules.transition(expected,expected.plan.revision,state)
            withContext(NonCancellable+Dispatchers.IO){HybridDraftStore(context,scope,account).replace(expected,next)}
            CalendarReviewJobs.cancelMatching(context,expected)
            check(ready(account));calendarDraft=next;calendarLoaded=true
        }
    }
    var forwardRows by mutableStateOf<List<ForwardChoice>>(emptyList());private set
    var forwardSourceTitle by mutableStateOf("");private set
    private var forwardSource:Long?=null
    private var attemptStartedThisConnection=false
    private fun forwardKind(message:TdApi.Message):ForwardKind? = when(message.content){
        is TdApi.MessageText->ForwardKind.TEXT
        is TdApi.MessagePhoto->ForwardKind.PHOTO
        is TdApi.MessageVideo->ForwardKind.VIDEO
        else->null
    }
    private fun choice(message:TdApi.Message):ForwardChoice? {
        val kind=forwardKind(message)?:return null
        if(message.id<=0||message.chatId==0L||message.date<=0||message.editDate<0||message.sendingState!=null||message.schedulingState!=null)return null
        return ForwardChoice(message.chatId,message.id,kind,message.date,message.editDate)
    }
    fun clearForwardSource(){
        if(operationBusy)return
        forwardRows=emptyList();forwardSource=null;forwardSourceTitle=""
    }
    fun loadForwardSource(chatId:Long){
        perform { account->
            forwardRows=emptyList();forwardSource=null;forwardSourceTitle=""
            check(destination?.chatId==chatId&&chatId in listedIds)
            val ownership=freshOwnership(account,chatId)
            check(ownership.ownedChannel&&ownership.assessment.state==DestinationPermissionState.AVAILABLE)
            val title=channelRows.firstOrNull{it.id==chatId}?.title?:error("SOURCE")
            val result=provider(account,TdApi.GetChatHistory(chatId,0L,0,10,false)) as? TdApi.Messages?:error("SOURCE")
            val rows=result.messages.filterNotNull().mapNotNull{choice(it)}.filter{it.sourceChat==chatId}.distinctBy{it.messageId}.take(10)
            check(ready(account))
            forwardSource=chatId;forwardSourceTitle=title;forwardRows=rows
        }
    }
    private suspend fun verifyForward(account:Long,selected:ForwardChoice,op:CommercialOperation){
        check(selected in forwardRows&&forwardSource==selected.sourceChat)
        val ownership=freshOwnership(account,selected.sourceChat,true)
        check(CommercialContentRules.permits(ownership,account,selected.sourceChat,op))
        val current=provider(account,TdApi.GetMessage(selected.sourceChat,selected.messageId)) as? TdApi.Message?:error("SOURCE")
        check(choice(current)==selected)
        val properties=provider(account,TdApi.GetMessageProperties(selected.sourceChat,selected.messageId)) as? TdApi.MessageProperties?:error("SOURCE")
        check(properties.canBeForwarded)
        val latest=provider(account,TdApi.GetMessage(selected.sourceChat,selected.messageId)) as? TdApi.Message?:error("SOURCE")
        check(choice(latest)==selected)
    }
    private fun scheduleRow(message:TdApi.Message):OwnerScheduledRow?{
        val s=message.schedulingState as? TdApi.MessageSchedulingStateSendAtDate?:return null
        if(!message.isOutgoing||message.id==0L||message.sendingState!=null||s.sendDate<=0||s.repeatPeriod<0)return null
        return OwnerScheduledRow(message.id,s.sendDate,s.repeatPeriod)
    }
    private suspend fun readScheduled(account:Long,chat:Long):OwnerScheduledSnapshot{
        val result=provider(account,TdApi.GetChatScheduledMessages(chat)) as? TdApi.Messages?:error("SCHEDULE_LIST")
        val rows=result.messages.filterNotNull().filter{it.chatId==chat}.mapNotNull{scheduleRow(it)}.distinctBy{it.messageId}.take(50)
        return OwnerScheduledSnapshot(account,chat,rows,result.totalCount!=rows.size||result.messages.size!=rows.size)
    }
    fun loadScheduled(chat:Long){
        perform { account->
            scheduledSnapshot=null;scheduleOutcome=null;duplicateDraft=null
            check(destination?.chatId==chat)
            val permission=freshOwnership(account,chat)
            check(permission.ownedChannel&&permission.assessment.state==DestinationPermissionState.AVAILABLE)
            val rows=withContext(Dispatchers.IO){journal.history(account)}
            check(ready(account));history=rows;lastRecord=rows.firstOrNull()
            scheduledSnapshot=readScheduled(account,chat)
        }
    }
    private suspend fun scheduleMessage(account:Long,chat:Long,expected:OwnerScheduledRow,allowForward:Boolean=false):TdApi.Message{
        val msg=provider(account,TdApi.GetMessage(chat,expected.messageId)) as? TdApi.Message?:error("SCHEDULE_CHANGED")
        check(msg.chatId==chat&&msg.mediaAlbumId==0L&&(allowForward||msg.forwardInfo==null)&&msg.paidMessageStarCount==0L&&scheduleRow(msg)==expected)
        return msg
    }
    fun controlScheduled(chat:Long,expected:OwnerScheduledRow,newAt:Int?,confirmed:Boolean){
        val generalControl=CommercialCandidateConfig.ownedScheduleControlEnabled(context)
        val privateControl=CommercialCandidateConfig.privateOwnedScheduleAllowed(context,chat)
        if(!confirmed||(!generalControl&&!privateControl))return
        if(scheduledSnapshot?.takeIf{it.chatId==chat&&!it.partial}?.rows?.contains(expected)!=true)return
        perform { account->
            scheduledSnapshot=null;scheduleOutcome=ScheduleControlOutcome.UNCONFIRMED
            val rows=withContext(Dispatchers.IO){journal.history(account)}
            fun now()=System.currentTimeMillis()/1000L
            check(OwnerPostRules.canStart(rows.firstOrNull()))
            check(OwnerScheduleControl.eligible(account,chat,expected,rows,now()))
            check(newAt==null||OwnerScheduleControl.validNewTime(expected,newAt,now()))
            val permission=freshOwnership(account,chat)
            val initial=readScheduled(account,chat)
            check(!initial.partial&&expected in initial.rows)
            check(newAt==null||OwnerScheduleControl.noTimeConflict(initial,expected.messageId,newAt))
            val msg=scheduleMessage(account,chat,expected,generalControl)
            val kind=forwardKind(msg)?:error("SCHEDULE_TYPE")
            if(!generalControl){
                // No media/forward/foreign schedule controls in private text acceptance.
                check(privateControl&&kind==ForwardKind.TEXT&&msg.content is TdApi.MessageText)
            }
            val op=CommercialForwardRules.operation(kind,expected.sendAt)
            check(CommercialContentRules.permits(permission,account,chat,op)&&CustomerLicenseOwner.permitsOperation(scope,op))
            val props=provider(account,TdApi.GetMessageProperties(chat,msg.id)) as? TdApi.MessageProperties?:error("SCHEDULE_PROPERTIES")
            scheduleMessage(account,chat,expected,generalControl)
            check(OwnerScheduleControl.eligible(account,chat,expected,rows,now()))
            check(newAt==null||OwnerScheduleControl.validNewTime(expected,newAt,now()))
            check(CustomerLicenseOwner.permitsOperation(scope,op))
            if(newAt!=null){
                val latest=readScheduled(account,chat)
                check(expected in latest.rows&&OwnerScheduleControl.noTimeConflict(latest,expected.messageId,newAt))
                scheduleMessage(account,chat,expected,generalControl)
                check(OwnerScheduleControl.eligible(account,chat,expected,rows,now())&&OwnerScheduleControl.validNewTime(expected,newAt,now()))
                check(CustomerLicenseOwner.permitsOperation(scope,op))
            }
            // Both cancel and edit require a fresh complete snapshot before mutation.
            val finalSnapshot=readScheduled(account,chat)
            check(!finalSnapshot.partial&&expected in finalSnapshot.rows)
            check(newAt==null||OwnerScheduleControl.noTimeConflict(finalSnapshot,expected.messageId,newAt))
            val finalMessage=scheduleMessage(account,chat,expected,generalControl)
            check(forwardKind(finalMessage)==kind&&
                OwnerScheduleControl.eligible(account,chat,expected,rows,now())&&
                (newAt==null||OwnerScheduleControl.validNewTime(expected,newAt,now())))
            if(!generalControl)check(finalMessage.content is TdApi.MessageText&&CommercialCandidateConfig.privateOwnedScheduleAllowed(context,chat))
            check(CommercialContentRules.permits(freshOwnership(account,chat),account,chat,op)&&CustomerLicenseOwner.permitsOperation(scope,op))
            val finalProps=provider(account,TdApi.GetMessageProperties(chat,expected.messageId)) as? TdApi.MessageProperties?:error("SCHEDULE_PROPERTIES")
            check(OwnerScheduleControl.eligible(account,chat,expected,rows,now())&&
                (newAt==null||OwnerScheduleControl.validNewTime(expected,newAt,now())))
            check(CustomerLicenseOwner.permitsOperation(scope,op))
            val command=if(newAt==null){
                check(props.canBeDeletedForAllUsers&&finalProps.canBeDeletedForAllUsers)
                TdApi.DeleteMessages(chat,longArrayOf(expected.messageId),true)
            }else{
                check(props.canEditSchedulingState&&finalProps.canEditSchedulingState)
                TdApi.EditMessageSchedulingState(chat,expected.messageId,TdApi.MessageSchedulingStateSendAtDate(newAt,0))
            }
            check(provider(account,command) is TdApi.Ok)
            val after=readScheduled(account,chat)
            scheduleOutcome=OwnerScheduleControl.outcome(account,chat,expected,newAt,after)
            scheduledSnapshot=after
        }
    }
    /** Duplicate a plain text schedule into an ephemeral draft only. No send. */
    fun prepareScheduleDraft(chat:Long,expected:OwnerScheduledRow){
        if(scheduledSnapshot?.takeIf{it.chatId==chat}?.rows?.contains(expected)!=true)return
        perform { account->
            duplicateDraft=null
            val rows=withContext(Dispatchers.IO){journal.history(account)}
            check(OwnerPostRules.canStart(rows.firstOrNull()))
            check(OwnerScheduleControl.eligible(account,chat,expected,rows,System.currentTimeMillis()/1000L))
            val permission=freshOwnership(account,chat)
            check(CommercialContentRules.permits(permission,account,chat,CommercialOperation.ONCE_TEXT))
            check(CustomerLicenseOwner.permitsOperation(scope,CommercialOperation.ONCE_TEXT))
            val msg=scheduleMessage(account,chat,expected)
            val props=provider(account,TdApi.GetMessageProperties(chat,msg.id)) as? TdApi.MessageProperties?:error("SCHEDULE_PROPERTIES")
            check(props.canBeForwarded)
            val body=(msg.content as? TdApi.MessageText)?.text?:error("TEXT_ONLY")
            check(body.entities.isEmpty()&&OwnerPostRules.validText(body.text))
            check(scheduleMessage(account,chat,expected).editDate==msg.editDate)
            check(ready(account))
            duplicateDraft=body.text
        }
    }
    fun clearDuplicateDraft(){duplicateDraft=null}
    fun loadHistory(){
        perform { account->
            val rows=withContext(Dispatchers.IO){journal.history(account)}
            check(ready(account));history=rows;lastRecord=rows.firstOrNull()
        }
    }
    /** Only after reconnect and explicit external review. No delivery claim or retry. */
    fun reviewUncertain(expected:OwnerPostRecord,confirmed:Boolean){
        if(!confirmed||attemptStartedThisConnection||expected.state!=OwnerPostState.IN_FLIGHT)return
        perform { account->
            check(expected.accountId==account&&ready(account))
            history=emptyList()
            val reviewed=withContext(NonCancellable+Dispatchers.IO){journal.acknowledgeUncertain(expected,account,true)}
            val rows=withContext(Dispatchers.IO){journal.history(account)}
            check(ready(account)&&rows.firstOrNull()==reviewed)
            lastRecord=reviewed;history=rows
            operationNotice="REVIEWED_UNCERTAIN"
        }
    }
    fun mayReview()=!attemptStartedThisConnection&&lastRecord?.state==OwnerPostState.IN_FLIGHT
    var operationBusy by mutableStateOf(false);private set
    var operationNotice by mutableStateOf("");private set
    private var listedIds:Set<Long> = emptySet()
    private data class Receipt(val oldId:Long,val state:OwnerPostState,val id:Long)
    private class Watch(val chat:Long,val at:Int,val topic:Int?){
        var temporary:Long?=null
        val early=LinkedHashMap<Long,Receipt>()
        val done=CompletableDeferred<Receipt>()
        fun add(r:Receipt){
            if(temporary==r.oldId)done.complete(r)
            else if(temporary==null&&early.size<16)early[r.oldId]=r
        }
        fun match(id:Long){temporary=id;early[id]?.let{done.complete(it)};early.clear()}
    }
    private var watch:Watch?=null
    private fun topicMatches(m:TdApi.Message,expected:Int?):Boolean =
        OwnedForumRules.matches(expected,(m.topicId as? TdApi.MessageTopicForum)?.forumTopicId)
    private fun scheduleMatches(m:TdApi.Message,at:Int):Boolean {
        val s=m.schedulingState
        return if(at==0)s==null else s is TdApi.MessageSchedulingStateSendAtDate&&s.sendDate==at&&s.repeatPeriod==0
    }
    private fun ready(account:Long):Boolean =
        allowed()&&pickerTarget==null&&gate.state.stage==AuthStage.READY&&!gate.state.busy&&gate.state.accountId==account
    private suspend fun provider(account:Long,f:TdApi.Function<*>):TdApi.Object {
        check(ready(account))
        val active=checkNotNull(client)
        val result=withTimeout(10_000L){
            suspendCancellableCoroutine<TdApi.Object>{c->active.send(f){r->if(c.isActive)c.resume(r)}}
        }
        check(ready(account)&&client===active)
        if(result is TdApi.Error&&result.code==429){close();error("RATE_LIMIT")}
        return result
    }
    private fun perform(block:suspend (Long)->Unit):Boolean{
        val account=gate.state.accountId?:return false
        if(!ready(account)||operationBusy)return false
        operationBusy=true;operationNotice=""
        trackIo {
            try{block(account)}
            catch(_:TimeoutCancellationException){invalidateReceiptView()}
            catch(e:CancellationException){invalidateReceiptView();throw e}
            catch(_:Exception){invalidateReceiptView()}
            finally{operationBusy=false}
        }
        return true
    }
    private fun invalidateReceiptView(){
        operationNotice="UNCONFIRMED";destination=null;lastRecord=null;history=emptyList();forumTopics=emptyList()
        scheduledSnapshot=null;duplicateDraft=null;calendarDraft=null;calendarLoaded=false
    }
    /** Explicit local chat search only. No public search, membership enumeration or join. */
    fun findChannels(query:String){
        if(!LiveChatRules.validSearch(query))return
        perform { account->
            channelRows=emptyList();listedIds=emptySet();destination=null;forumTopics=emptyList()
            scheduledSnapshot=null;scheduleOutcome=null;duplicateDraft=null
            val result=withTimeout(60_000L){
                val list=provider(account,TdApi.SearchChats(query.trim(),null,LiveChatRules.LIMIT)) as? TdApi.Chats?:error("CHAT_LIST")
                val rows=mutableListOf<LiveChatRow>()
                for(id in LiveChatRules.boundedIds(list.chatIds)){
                    val chat=provider(account,TdApi.GetChat(id)) as? TdApi.Chat?:continue
                    val kind=when(val type=chat.type){
                        is TdApi.ChatTypeBasicGroup->LiveChatKind.GROUP
                        is TdApi.ChatTypeSupergroup->if(type.isChannel)LiveChatKind.CHANNEL else LiveChatKind.GROUP
                        else->null
                    }
                    if(chat.id==id&&kind!=null)rows.add(LiveChatRow(id,LiveChatRules.title(chat.title),kind))
                }
                rows.toList()
            }
            check(ready(account));channelRows=result;listedIds=result.map{it.id}.toSet()
        }
    }
    private suspend fun freshOwnership(account:Long,chatId:Long,source:Boolean=false):LiveDestinationPermission {
        check(chatId in listedIds||(source&&forwardSource==chatId))
        fun denied()=LiveDestinationPermission(chatId,account,DestinationAssessment(DestinationPermissionState.UNKNOWN))
        val chat=provider(account,TdApi.GetChat(chatId)) as? TdApi.Chat?:return denied()
        val type=chat.type as? TdApi.ChatTypeSupergroup?:return denied()
        if(chat.id!=chatId||!type.isChannel)return denied()
        val group=provider(account,TdApi.GetSupergroup(type.supergroupId)) as? TdApi.Supergroup?:return denied()
        if(group.id!=type.supergroupId||!group.isChannel||group.isForum||group.isDirectMessagesGroup||
            group.isBroadcastGroup||group.paidMessageStarCount!=0L||group.restrictionInfo!=null)return denied()
        val member=provider(account,TdApi.GetChatMember(chatId,TdApi.MessageSenderUser(account))) as? TdApi.ChatMember?:return denied()
        val sender=member.memberId as? TdApi.MessageSenderUser?:return denied()
        val status=member.status as? TdApi.ChatMemberStatusCreator?:return denied()
        if(sender.userId!=account||!status.isMember)return denied()
        val facts=DestinationFacts(LiveChatKind.CHANNEL,DestinationRole.OWNER)
        return LiveDestinationPermission(chatId,account,DestinationPermissionRules.assess(facts),true)
    }
    private fun content(p:TdApi.ChatPermissions?)=if(p==null)ContentPermissions() else ContentPermissions(p.canSendBasicMessages,p.canSendPhotos,p.canSendVideos)
    /** Fresh group inspection; membership alone is never proof of consent to advertise. */
    private suspend fun inspectGroup(account:Long,chatId:Long):LiveDestinationPermission{
        check(chatId in listedIds)
        fun unknown()=LiveDestinationPermission(chatId,account,DestinationAssessment(DestinationPermissionState.UNKNOWN))
        val chat=provider(account,TdApi.GetChat(chatId)) as? TdApi.Chat?:return unknown()
        if(chat.id!=chatId)return unknown()
        var forum=false
        val unsupported=when(val type=chat.type){
            is TdApi.ChatTypeBasicGroup->{
                val group=provider(account,TdApi.GetBasicGroup(type.basicGroupId)) as? TdApi.BasicGroup?:return unknown()
                if(group.id!=type.basicGroupId)return unknown()
                !group.isActive||group.upgradedToSupergroupId!=0L
            }
            is TdApi.ChatTypeSupergroup->{
                val group=provider(account,TdApi.GetSupergroup(type.supergroupId)) as? TdApi.Supergroup?:return unknown()
                if(group.id!=type.supergroupId||type.isChannel||group.isChannel)return unknown()
                forum=group.isForum
                group.isDirectMessagesGroup||group.isBroadcastGroup||group.paidMessageStarCount!=0L||group.restrictionInfo!=null
            }
            else->return unknown()
        }
        if(unsupported)return LiveDestinationPermission(chatId,account,DestinationAssessment(DestinationPermissionState.UNSUPPORTED))
        val member=provider(account,TdApi.GetChatMember(chatId,TdApi.MessageSenderUser(account))) as? TdApi.ChatMember?:return unknown()
        val sender=member.memberId as? TdApi.MessageSenderUser?:return unknown()
        if(sender.userId!=account)return unknown()
        val status=member.status
        val role=when(status){
            is TdApi.ChatMemberStatusCreator->if(status.isMember)DestinationRole.OWNER else DestinationRole.NON_MEMBER
            is TdApi.ChatMemberStatusAdministrator->DestinationRole.ADMIN
            is TdApi.ChatMemberStatusMember->if(status.memberUntilDate==0)DestinationRole.MEMBER else DestinationRole.UNKNOWN
            is TdApi.ChatMemberStatusRestricted->if(status.isMember)DestinationRole.RESTRICTED_MEMBER else DestinationRole.NON_MEMBER
            is TdApi.ChatMemberStatusLeft,is TdApi.ChatMemberStatusBanned->DestinationRole.NON_MEMBER
            else->DestinationRole.UNKNOWN
        }
        if(forum&&role!=DestinationRole.OWNER)return LiveDestinationPermission(chatId,account,DestinationAssessment(DestinationPermissionState.UNSUPPORTED))
        val facts=DestinationFacts(LiveChatKind.GROUP,role,general=content(chat.permissions),personal=content((status as? TdApi.ChatMemberStatusRestricted)?.permissions))
        return LiveDestinationPermission(chatId,account,DestinationPermissionRules.assess(facts),groupManager=role==DestinationRole.OWNER||role==DestinationRole.ADMIN,forumOwner=forum)
    }
    private fun forumChoice(account:Long,chat:Long,topic:TdApi.ForumTopic):OwnedForumTopic?{
        val info=topic.info?:return null
        if(info.chatId!=chat||info.isClosed||info.isHidden)return null
        return OwnedForumTopic(account,chat,info.forumTopicId,LiveChatRules.title(info.name)).takeIf(OwnedForumRules::valid)
    }
    fun loadForumTopics(chat:Long){
        perform { account->
            forumTopics=emptyList()
            check(destination?.chatId==chat&&destination?.forumOwner==true)
            val fresh=inspectGroup(account,chat)
            check(fresh.forumOwner&&fresh.groupManager&&fresh.assessment.content.text)
            val topics=provider(account,TdApi.GetForumTopics(chat,"",0L,false,true,0,0L,0,OwnedForumRules.LIMIT)) as? TdApi.ForumTopics?:error("FORUM")
            val rows=topics.topics.filterNotNull().mapNotNull{forumChoice(account,chat,it)}.distinctBy{it.topicId}.take(OwnedForumRules.LIMIT)
            check(ready(account));forumTopics=rows
        }
    }
    private suspend fun verifyForumTopic(account:Long,chat:Long,expected:OwnedForumTopic){
        check(expected in forumTopics)
        val topic=provider(account,TdApi.GetForumTopic(chat,expected.topicId)) as? TdApi.ForumTopic?:error("FORUM")
        check(forumChoice(account,chat,topic)==expected)
    }
    fun inspectChannel(chatId:Long){
        perform { account->
            destination=null;scheduledSnapshot=null;scheduleOutcome=null;duplicateDraft=null;forumTopics=emptyList()
            check(chatId in listedIds)
            val row=channelRows.firstOrNull{it.id==chatId}?:error("CHAT_LIST")
            val result=if(row.kind==LiveChatKind.GROUP)inspectGroup(account,chatId)else freshOwnership(account,chatId)
            val last=withContext(Dispatchers.IO){journal.last(account)}
            check(ready(account));lastRecord=last;destination=result
        }
    }
    /** Single user-confirmed text or local media, no repeat, no automatic retry.
     * No dispatch before durable marker, fresh provider ownership and current lease.
     * Remains hard-locked until actual native and physical acceptance. */
    fun postContent(chatId:Long,text:String,at:Int,media:OwnerMediaInput?,confirmed:Boolean,forward:ForwardChoice?=null,groupConsent:Boolean=false,forumTopic:OwnedForumTopic?=null):Boolean{
        if(!confirmed)return false
        val group=channelRows.firstOrNull{it.id==chatId}?.kind==LiveChatKind.GROUP
        if(group){
            if(!groupConsent||forward!=null||at!=0||!CommercialCandidateConfig.groupSingleTextEnabled(context))return false
            if(media!=null&&!CommercialCandidateConfig.groupSingleMediaEnabled(context))return false
        }else if(groupConsent)return false
        if(forumTopic!=null&&(!group||media!=null||forward!=null||at!=0||forumTopic !in forumTopics))return false
        if(forward!=null){
            if(group||media!=null||text.isNotEmpty()||!CommercialCandidateConfig.ownedForwardEnabled(context)||
                (at!=0&&!CommercialCandidateConfig.ownedScheduledForwardEnabled(context))||
                forward !in forwardRows||forwardSource!=forward.sourceChat)return false
        }else if(!group&&!(if(media==null)CommercialCandidateConfig.ownedTextEnabled(context)||
            CommercialCandidateConfig.privateOwnedTextAllowed(context,chatId,at)
            else CommercialCandidateConfig.ownedMediaEnabled(context)))return false
        val op=if(forward!=null)CommercialForwardRules.operation(forward.kind,at) else when(media?.kind){
            null->CommercialTextRules.operation(at)
            OwnerMediaKind.PHOTO->if(at==0)CommercialOperation.PHOTO else CommercialOperation.ONCE_PHOTO
            OwnerMediaKind.VIDEO->if(at==0)CommercialOperation.VIDEO else CommercialOperation.ONCE_VIDEO
        }
        fun valid()=if(forward==null)CommercialContentRules.valid(text,op,at,System.currentTimeMillis()/1000L)
            else CommercialForwardRules.admission(forward,chatId,at,System.currentTimeMillis()/1000L,
                destination?.ownedChannel==true,CommercialCandidateConfig.ownedScheduledForwardEnabled(context))
        if(!valid())return false
        val account=gate.state.accountId?:return false
        val selected=destination?:return false
        fun eligible(p:LiveDestinationPermission,identity:Long)=if(forumTopic!=null)
            OwnedForumRules.permits(p,identity,chatId,forumTopic,groupConsent)&&op==CommercialOperation.TEXT
            else if(group)GroupSinglePostRules.permits(p,identity,chatId,groupConsent,op,CommercialCandidateConfig.groupSingleMediaEnabled(context)) else CommercialContentRules.permits(p,identity,chatId,op)
        if(!CustomerLicenseOwner.permitsOperation(scope,op)||chatId !in listedIds||
            !eligible(selected,account)||!OwnerPostRules.canStart(lastRecord))return false
        return perform { account->
            fun permitted()=ready(account)&&CustomerLicenseOwner.permitsOperation(scope,op)
            check(permitted()&&chatId in listedIds)
            check(eligible(checkNotNull(destination),account))
            attemptStartedThisConnection=true
            history=emptyList();scheduledSnapshot=null;duplicateDraft=null
            val record=withContext(NonCancellable+Dispatchers.IO){journal.begin(account,chatId,at)}
            lastRecord=record
            var invoked=false
            val w=Watch(chatId,at,forumTopic?.topicId);watch=w
            try{
                check(permitted())
                val staged=if(media==null)null else withContext(Dispatchers.IO){
                    val ioContext=currentCoroutineContext()
                    OwnerMediaStage.prepare(context,scope.slot,record.attempt,media,text){ioContext.ensureActive()}
                }
                check(permitted())
                val fresh=if(group)inspectGroup(account,chatId)else freshOwnership(account,chatId)
                check(eligible(fresh,account))
                if(forward!=null)verifyForward(account,forward,op)
                if(forumTopic!=null)verifyForumTopic(account,chatId,forumTopic)
                if(at>0){
                    val snapshot=readScheduled(account,chatId)
                    check(OwnerScheduleControl.noTimeConflict(snapshot,null,at)){"SCHEDULE_TIME_CONFLICT_OR_PARTIAL"}
                }
                check(permitted()&&valid())
                val active=checkNotNull(client)
                val options=TdApi.MessageSendOptions().apply{
                    disableNotification=true;allowPaidBroadcast=false;paidMessageStarCount=0;onlyPreview=false
                    if(at>0)schedulingState=TdApi.MessageSchedulingStateSendAtDate(at,0)
                }
                // Capture the outer request values explicitly; generated TDLib
                // fields have the same names as the enclosing Kotlin variables.
                val targetChatId=chatId
                val sendOptions=options
                val request:TdApi.Function<out TdApi.Object> = if(forward==null){
                    val input=staged?.second?:TdApi.InputMessageText(TdApi.FormattedText(text,emptyArray<TdApi.TextEntity>()),
                        TdApi.LinkPreviewOptions(true,"",false,false,false),false)
                    TdApi.SendMessage(targetChatId,forumTopic?.let{TdApi.MessageTopicForum(it.topicId)},null,sendOptions,null,input)
                }else{
                    TdApi.ForwardMessages().apply{
                        this.chatId=targetChatId
                        fromChatId=forward.sourceChat
                        messageIds=longArrayOf(forward.messageId)
                        this.options=sendOptions
                        sendCopy=false
                        removeCaption=false
                    }
                }
                val response=withTimeout(30_000L){
                    suspendCancellableCoroutine<TdApi.Object>{c->
                        check(permitted()&&client===active)
                        invoked=true
                        active.send(request){r->if(c.isActive)c.resume(r)}
                    }
                }
                check(permitted()&&client===active)
                if(response is TdApi.Error&&response.code==429){close();error("RATE_LIMIT")}
                val msg=if(forward==null)response as? TdApi.Message
                    else (response as? TdApi.Messages)?.messages?.singleOrNull()
                checkNotNull(msg){"UNCONFIRMED"}
                check(msg.chatId==chatId&&msg.isOutgoing&&msg.id!=0L&&scheduleMatches(msg,at)&&topicMatches(msg,forumTopic?.topicId))
                val receipt=when(msg.sendingState){
                    null->Receipt(msg.id,CommercialTextRules.receiptState(at),msg.id)
                    is TdApi.MessageSendingStateFailed->Receipt(msg.id,OwnerPostState.FAILED,0)
                    is TdApi.MessageSendingStatePending->{w.match(msg.id);withTimeout(if(media==null)45_000L else 180_000L){w.done.await()}}
                    else->error("UNCONFIRMED")
                }
                check(permitted())
                lastRecord=withContext(NonCancellable+Dispatchers.IO){journal.finish(record,receipt.state,receipt.id).also{staged?.first?.delete()}}
                operationNotice=lastRecord?.state?.name?:"UNCONFIRMED"
            }catch(e:Exception){
                if(!invoked){
                    lastRecord=withContext(NonCancellable+Dispatchers.IO){journal.finish(record,OwnerPostState.NOT_DISPATCHED,0).also{OwnerMediaStage.cleanupUnsent(context,scope.slot,record.attempt)}}
                    operationNotice=OwnerPostState.NOT_DISPATCHED.name
                    if(e is CancellationException)throw e
                }else throw e
            }finally{watch=null}
        }
    }
    private var authTimer:Pair<Ticket,Runnable>?=null
    private fun clearAuthTimer(ticket:Ticket?=null){
        val current=authTimer?:return
        if(ticket==null||current.first==ticket){
            main.removeCallbacks(current.second)
            authTimer=null
        }
    }
    private fun clearStaleAuthTimer(){
        val current=authTimer?:return
        if(!gate.isPending(current.first))clearAuthTimer(current.first)
    }
    private var closeTimer:Runnable?=null
    private var expiryTimer:Runnable?=null
    private var pauseTimer:Runnable?=null
    private var pauseDeadline:Long?=null
    var pickerTarget by mutableStateOf<Long?>(null);private set
    private var pickerUntil:Long?=null
    private var pickerTimer:Runnable?=null
    fun prepareMediaPicker(chat:Long):Boolean {
        val account=gate.state.accountId?:return false
        if(!ready(account)||operationBusy||ioInFlight!=0||destination?.chatId!=chat||destination?.accountId!=account)return false
        val deadline=CommercialAuthPauseRules.deadline(gate.state.stage,false,0,android.os.SystemClock.elapsedRealtime(),CustomerLicenseOwner.remainingMillis(scope),true)?:return false
        pickerTarget=chat;pickerUntil=deadline
        val timer=Runnable{if(pickerTarget!=null)close()};pickerTimer=timer
        main.postDelayed(timer,(deadline-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        return true
    }
    private fun clearPicker(){pickerTimer?.let{main.removeCallbacks(it)};pickerTimer=null;pickerTarget=null;pickerUntil=null}
    fun finishMediaPicker(chat:Long):Boolean {
        if(pickerTarget!=chat)return false
        val valid=!closed&&!stopping&&gate.state.stage==AuthStage.READY&&destination?.chatId==chat&&
            CommercialAuthPauseRules.canResume(pickerUntil,android.os.SystemClock.elapsedRealtime(),true)
        clearPicker()
        if(!valid)close()
        return valid
    }
    private fun clearPause(){
        pauseTimer?.let{main.removeCallbacks(it)}
        pauseTimer=null;pauseDeadline=null
    }
    /** Called immediately before foreground authorization is withdrawn. */
    fun pauseForCode():Boolean {
        if(!allowed()||client==null||pauseDeadline!=null)return false
        val now=android.os.SystemClock.elapsedRealtime()
        val deadline=CommercialAuthPauseRules.deadline(gate.state.stage,gate.state.busy||operationBusy,ioInFlight,
            now,CustomerLicenseOwner.remainingMillis(scope),pickerTarget!=null)?:return false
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
        released(logoutTracker.proof())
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
            // Only updates consumed by this adapter enter the UI queue; no cross-thread state reads.
            client=Client.create({u->
                if(u is TdApi.UpdateAuthorizationState||u is TdApi.UpdateMessageSendSucceeded||u is TdApi.UpdateMessageSendFailed)
                    main.post{if(!closed)update(u)}
            },
                {main.post{if(!closed)transportFailed()}},{main.post{if(!closed)transportFailed()}})
        }catch(_:Exception){
            // Do not release the process owner on ambiguous Client.create failure.
            stopping=true;expiryTimer?.let{main.removeCallbacks(it)};gate.update(AuthStage.BLOCKED);emit()
        }
    }
    private fun update(value:TdApi.Object){
        if(value is TdApi.UpdateMessageSendSucceeded){
            val w=watch;val m=value.message
            if(w!=null&&m.chatId==w.chat&&m.isOutgoing&&m.id!=0L&&m.sendingState==null&&scheduleMatches(m,w.at)&&topicMatches(m,w.topic))
                w.add(Receipt(value.oldMessageId,CommercialTextRules.receiptState(w.at),m.id))
            return
        }
        if(value is TdApi.UpdateMessageSendFailed){
            val w=watch;val m=value.message
            if(w!=null&&m.chatId==w.chat&&m.isOutgoing&&topicMatches(m,w.topic))w.add(Receipt(value.oldMessageId,OwnerPostState.FAILED,0))
            return
        }
        if(value !is TdApi.UpdateAuthorizationState)return
        if(value.authorizationState is TdApi.AuthorizationStateLoggingOut)logoutTracker.providerLoggingOut()
        if(value.authorizationState is TdApi.AuthorizationStateClosed)logoutTracker.providerClosed()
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
            closed=true;stopping=true;client=null;watch?.done?.cancel();closeTimer?.let{main.removeCallbacks(it)}
            stopAdmission()
            gate.update(AuthStage.CLOSED);emit();releaseIfFinished();return
        }
        if(stopping){if(stage==AuthStage.CLOSING){gate.update(stage);emit()};return}
        if(stage==AuthStage.CLOSING){providerClosing();return}
        if(pauseDeadline!=null){
            // While paused only an unchanged waiting-state notification is tolerated.
            // Any transition requires explicit foreground reconnection, not background authentication.
            if(stage!=gate.state.stage||android.os.SystemClock.elapsedRealtime()>=checkNotNull(pauseDeadline))close()
            return
        }
        if(!allowed()){close();return}
        if(stage==AuthStage.VERIFY_IDENTITY&&gate.state.stage==AuthStage.READY)return
        gate.update(stage);clearStaleAuthTimer();emit()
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
                    applicationVersion=com.nativeautoposter.pro.BuildConfig.VERSION_NAME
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
    /** Explicit account logout, not slot removal or automatic switching. */
    fun logout(confirmed:Boolean):Boolean {
        val account=gate.state.accountId?:return false
        if(!confirmed||operationBusy||!ready(account))return false
        logoutTracker.request(account)
        request(AuthAction.LOGOUT,TdApi.LogOut())
        return true
    }
    private fun request(action:AuthAction,function:TdApi.Function<*>){
        if(!allowed()){close();return}
        val active=client?:return
        val ticket=gate.begin(action)?:return
        emit()
        clearAuthTimer()
        val timeout=Runnable{
            clearAuthTimer(ticket)
            if(!closed&&gate.isPending(ticket)){gate.timeout(ticket);emit();close()}
        }
        authTimer=ticket to timeout
        main.postDelayed(timeout,45_000L)
        try{
            active.send(function){result->main.post{
                if(closed||stopping||!gate.isPending(ticket)){clearAuthTimer(ticket);return@post}
                if(!allowed()){clearAuthTimer(ticket);close();return@post}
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
                        finally{clearAuthTimer(ticket)}
                    }
                    return@post
                }
                clearAuthTimer(ticket)
                val error=if(result is TdApi.Error){
                    when(result.code){429->"RATE_LIMIT";in 500..599->"NETWORK";else->"REJECTED"}
                }else if(result is TdApi.Ok&&action!=AuthAction.IDENTITY)null else "NATIVE_ERROR"
                gate.complete(ticket,error=error);emit()
                if(action==AuthAction.LOGOUT){
                    // Acknowledgement is not closure. Retain the owner until the actual Closed update.
                    if(error==null)providerClosing() else {logoutTracker.invalidate();close()}
                }else if(action==AuthAction.IDENTITY||action==AuthAction.PARAMETERS&&error!=null||error=="RATE_LIMIT")close()
            }}
        }catch(_:Exception){clearAuthTimer(ticket);gate.complete(ticket,error="NATIVE_ERROR");emit();close()}
    }
    private fun stopAdmission(){
        stopping=true
        watch?.done?.cancel();destination=null;listedIds=emptySet();channelRows=emptyList();forumTopics=emptyList()
        forwardRows=emptyList();forwardSource=null;forwardSourceTitle=""
        scheduledSnapshot=null;duplicateDraft=null;calendarDraft=null;calendarLoaded=false
        clearPause();clearPicker();clearAuthTimer()
        expiryTimer?.let{main.removeCallbacks(it)};expiryTimer=null
        CustomerLicenseOwner.disconnected(scope)
    }
    private fun armCloseDeadline(){
        closeTimer?.let{main.removeCallbacks(it)}
        val timer=Runnable{if(!closed){logoutTracker.invalidate();gate.closeWaitExpired();emit()}}
        closeTimer=timer;main.postDelayed(timer,60_000L)
    }
    private fun providerClosing(){
        if(closed||stopping)return
        stopAdmission()
        gate.update(AuthStage.CLOSING);emit()
        armCloseDeadline()
    }
    private fun transportFailed(){
        // Even while closing, a transport failure invalidates retirement evidence.
        logoutTracker.invalidate()
        close()
    }
    fun close(){
        if(closed||stopping)return
        // Ordinary close, timeout and transport failure cannot certify logout.
        logoutTracker.invalidate()
        stopAdmission()
        gate.update(AuthStage.BLOCKED);emit()
        val active=client?:return
        gate.update(AuthStage.CLOSING);emit()
        armCloseDeadline()
        try{active.send(TdApi.Close()){ /* Only provider Closed releases ownership. */ }}
        catch(_:Exception){gate.closeWaitExpired();emit()}
    }
}
private object CommercialNativeOwner{
    var state by mutableStateOf(AuthSnapshot());private set
    var session by mutableStateOf<CommercialNativeSession?>(null);private set
    var logoutProof by mutableStateOf<CommercialLogoutProof?>(null);private set
    fun forgetProof(scope:AccountScope){if(logoutProof?.scope==scope)logoutProof=null}
    fun start(context:Context,scope:AccountScope){
        if(session!=null||!CustomerLicenseOwner.allows(scope))return
        val config=CommercialCandidateConfig.appConfig(context)?:return
        logoutProof=null
        val next=CommercialNativeSession(context.applicationContext,scope,config,{state=it},{proof->logoutProof=proof;session=null})
        session=next
        next.start()
    }
    fun close(){session?.close()}
}
internal fun nativeCommercialIdle():Boolean=CommercialNativeOwner.session==null
internal fun nativeCommercialLogoutProof(scope:AccountScope):CommercialLogoutProof?=
    CommercialNativeOwner.logoutProof?.takeIf{it.scope==scope&&nativeCommercialIdle()}
internal fun nativeCommercialForgetLogoutProof(scope:AccountScope)=CommercialNativeOwner.forgetProof(scope)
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
    // A stale explicit selection never silently switches to another account.
    val selectedScope=selected?:slots.firstOrNull()?.scope
    val index=slots.indexOfFirst{it.scope==selectedScope}
    // Ephemeral attachment tied to the selected slot, never reused by another account.
    var media by remember{mutableStateOf<OwnerMediaInput?>(null)}
    var mediaScope by remember{mutableStateOf<AccountScope?>(null)}
    var pickerScope by remember{mutableStateOf<AccountScope?>(null)}
    val clearPicked:()->Unit={media=null;mediaScope=null}
    val choosePhoto=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        val chosen=pickerScope;pickerScope=null
        if(uri?.scheme=="content"&&chosen!=null&&chosen==selectedScope&&session==null){
            media=OwnerMediaInput(uri,OwnerMediaKind.PHOTO);mediaScope=chosen
        }
    }
    val chooseVideo=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        val chosen=pickerScope;pickerScope=null
        if(uri?.scheme=="content"&&chosen!=null&&chosen==selectedScope&&session==null){
            media=OwnerMediaInput(uri,OwnerMediaKind.VIDEO);mediaScope=chosen
        }
    }
    var expanded by remember{mutableStateOf(false)}
    var input by remember(state.stage,session,CustomerLicenseOwner.isForeground){mutableStateOf("")}
    val enabled=CustomerLicenseOwner.isForeground&&!state.busy&&!CustomerLicenseOwner.busy
    Text(tr("Telegram অ্যাকাউন্ট","Telegram accounts"),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
    if(!configured){
        OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(tr("সংযোগ এখনো চালু নয়","Connection unavailable"),style=MaterialTheme.typography.titleMedium)
                Text(tr("অ্যাডমিনের পরবর্তী যাচাইকৃত বিল্ড প্রয়োজন।","An administrator-provisioned verified build is required."),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    // A snapshot is display-only; every start/action rechecks live monotonic lease.
    if(session==null){
        if(CommercialCandidateConfig.ownedMediaEnabled(context)||CommercialCandidateConfig.groupSingleMediaEnabled(context)){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(enabled=enabled&&index>=0,onClick={pickerScope=selectedScope;choosePhoto.launch("image/*")},modifier=Modifier.weight(1f)){Text(tr("ছবি বাছাই","Choose photo"))}
                OutlinedButton(enabled=enabled&&index>=0,onClick={pickerScope=selectedScope;chooseVideo.launch("video/mp4")},modifier=Modifier.weight(1f)){Text(tr("ভিডিও বাছাই","Choose video"))}
            }
            Text(tr("JPEG/PNG সর্বোচ্চ ১০ MiB · MP4 (H.264) সর্বোচ্চ ৫০ MiB / ১০ মিনিট।","JPEG/PNG up to 10 MiB · MP4 (H.264) up to 50 MiB / 10 minutes."),style=MaterialTheme.typography.bodySmall)
            Text(tr("ফাইল সরাসরি Telegram-এ যাবে। আলাদা হোস্টিং নেই।","Files go directly to Telegram. No separate hosting."),style=MaterialTheme.typography.bodySmall)
            media?.takeIf{mediaScope==selectedScope}?.let{picked->
                OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp)){
                    Row(Modifier.padding(12.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(if(picked.kind==OwnerMediaKind.PHOTO)tr("ছবি নির্বাচিত","Photo selected")else tr("ভিডিও নির্বাচিত","Video selected"),style=MaterialTheme.typography.titleSmall)
                            Text(tr("পাঠানোর আগে ফাইল যাচাই হবে","File checked before sending"),style=MaterialTheme.typography.bodySmall)
                        }
                        TextButton(enabled=enabled,onClick=clearPicked){Text(tr("সরান","Clear"))}
                    }
                }
            }
        }
        Text(tr("১. অ্যাকাউন্ট নির্বাচন করুন","1. Choose an account"),style=MaterialTheme.typography.titleMedium)
        if(slots.isEmpty())Text(tr("উপরে লাইসেন্স থেকে একটি খালি স্লট বরাদ্দ করুন।","Allocate an empty slot in the license section above."))
        Box {
            OutlinedButton(enabled=enabled&&slots.isNotEmpty(),onClick={expanded=true},modifier=Modifier.fillMaxWidth()){
                Text(if(index>=0)tr("স্লট ","Slot ")+(index+1) else tr("স্লট নির্বাচন","Select slot"))
            }
            DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){
                slots.forEachIndexed{i,slot->
                    DropdownMenuItem(text={Text(tr("স্লট ","Slot ")+(i+1)+if(slot.providerId!=null)tr(" · আগে যাচাইকৃত"," · Previously verified")else tr(" · খালি"," · Empty"))},
                        onClick={if(selectedScope!=slot.scope){clearPicked();pickerScope=null};selected=slot.scope;expanded=false})
                }
            }
        }
        Button(enabled=enabled&&index>=0,onClick={selectedScope?.let{CommercialNativeOwner.start(context,it)}},modifier=Modifier.fillMaxWidth()){
            Text(tr("Telegram সংযোগ করুন","Connect Telegram"))
        }
        val used=slots.getOrNull(index)?.takeIf{it.phase==SlotPhase.VERIFIED}
        val logoutProof=used?.let{nativeCommercialLogoutProof(it.scope)}
        var retireReview by remember(logoutProof,enabled){mutableStateOf(false)}
        if(logoutProof!=null){
            OutlinedButton(enabled=enabled&&pickerScope==null,onClick={retireReview=true},modifier=Modifier.fillMaxWidth()){
                Text(tr("লগআউট করা স্লট মুক্ত করুন","Release logged-out slot"))
            }
            if(retireReview&&enabled)AlertDialog(
                onDismissRequest={retireReview=false},
                title={Text(tr("ব্যবহৃত স্লট মুক্ত করবেন?","Release used slot?"))},
                text={Text(tr("পুরোনো স্থানীয় রেকর্ড রাখা হবে, তবে নতুন স্লটে দেখা যাবে না। Telegram-এ আগে জমা দেওয়া শিডিউল বাতিল হবে না। অনিশ্চিত পোস্ট থাকলে স্লট মুক্ত হবে না।","Old local records are retained but will not appear in a new slot. Previously submitted Telegram schedules are not cancelled. An unresolved send blocks release."))},
                confirmButton={TextButton(onClick={retireReview=false;clearPicked();pickerScope=null;CustomerLicenseOwner.releaseLoggedOutSlot(logoutProof.scope)}){Text(tr("মুক্ত করুন","Release"))}},
                dismissButton={TextButton(onClick={retireReview=false}){Text(tr("বাতিল","Cancel"))}})
        }
        val unused=slots.getOrNull(index)?.takeIf{it.phase==SlotPhase.RESERVED&&it.providerId==null}
        var releaseReview by remember(unused,enabled){mutableStateOf(false)}
        if(unused!=null){
            OutlinedButton(enabled=enabled&&pickerScope==null,onClick={releaseReview=true},modifier=Modifier.fillMaxWidth()){
                Text(tr("অব্যবহৃত স্লট সরান","Release unused slot"))
            }
            if(releaseReview&&enabled)AlertDialog(
                onDismissRequest={releaseReview=false},
                title={Text(tr("খালি স্লট মুক্ত করবেন?","Release unused slot?"))},
                text={Text(tr("কখনো সংযুক্ত না হওয়া স্লটই মুক্ত হবে। Telegram ডেটা বা encryption key মোছা হবে না।","Only a never-connected reservation will be released. No Telegram data or encryption key will be deleted."))},
                confirmButton={TextButton(onClick={releaseReview=false;clearPicked();pickerScope=null;CustomerLicenseOwner.releaseUnusedSlot(unused.scope)}){Text(tr("মুক্ত করুন","Release"))}},
                dismissButton={TextButton(onClick={releaseReview=false}){Text(tr("বাতিল","Cancel"))}})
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
    Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),
        colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant)){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(tr("সংযোগের অবস্থা","Connection status"),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stageLabel,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
            if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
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
            val validInput=when(state.stage){
                AuthStage.PHONE->input.matches(Regex("\\+[1-9][0-9]{6,14}"))
                AuthStage.CODE->input.length in 1..32
                AuthStage.PASSWORD->input.length in 1..256
                else->false
            }
            Button(enabled=enabled&&validInput,onClick={
                val v=input;input=""
                when(state.stage){AuthStage.PHONE->session.phone(v);AuthStage.CODE->session.code(v);AuthStage.PASSWORD->session.password(v);else->Unit}
            },modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(16.dp)){Text(tr("যাচাই করুন","Verify"))}
        }
        AuthStage.READY->{
            val activeSlot=slots.indexOfFirst{it.scope==session.scope}
            Text(tr("Telegram পরিচয় যাচাই হয়েছে।","Telegram identity verified.")+if(activeSlot>=0)" · "+tr("স্লট ","Slot ")+(activeSlot+1) else "")
            CommercialOwnedChannelPanel(session,bn,enabled,media?.takeIf{mediaScope==session.scope},clearPicked,{ picked->media=picked;mediaScope=session.scope })
        }
        AuthStage.BLOCKED->Text(tr("সংযোগ বন্ধ বা অনিশ্চিত। প্রয়োজনে অ্যাপ প্রক্রিয়া পুনরায় শুরু করুন।","Connection blocked or uncertain. Restart the app process if necessary."),color=MaterialTheme.colorScheme.error)
        else->Unit
    }
    state.error?.let{code->
        val message=when(code){
            "REJECTED"->tr("তথ্যটি গ্রহণ করা হয়নি। যাচাই করে আবার দিন।","Not accepted. Check your input.")
            "NETWORK"->tr("ইন্টারনেট সংযোগ পরীক্ষা করুন।","Check your internet connection.")
            "RATE_LIMIT"->tr("Telegram সাময়িক সীমা দিয়েছে। পরে চেষ্টা করুন।","Telegram rate limit. Try later.")
            "TIMEOUT"->tr("সংযোগের ফল নিশ্চিত নয়। পুনরায় সংযোগের আগে যাচাই করুন।","Connection unconfirmed. Check before reconnecting.")
            "STORAGE","IDENTITY_MISMATCH","DUPLICATE_IDENTITY"->tr("অ্যাকাউন্ট পরিচয় বা নিরাপদ স্টোরেজ যাচাই ব্যর্থ।","Account identity or secure storage verification failed.")
            else->tr("সংযোগ যাচাই ব্যর্থ।","Connection verification failed.")
        }
        Text(message,color=MaterialTheme.colorScheme.error)
    }
    var switchExpanded by remember(session){mutableStateOf(false)}
    if(state.stage==AuthStage.READY&&slots.size>1){
        Box {
            OutlinedButton(enabled=enabled&&!session.operationBusy&&session.pickerTarget==null,onClick={switchExpanded=true},modifier=Modifier.fillMaxWidth()){Text(tr("অন্য অ্যাকাউন্ট নির্বাচন","Choose another account"))}
            DropdownMenu(expanded=switchExpanded,onDismissRequest={switchExpanded=false}){
                slots.forEachIndexed{i,slot->
                    if(slot.scope!=session.scope)DropdownMenuItem(text={Text(tr("স্লট ","Slot ")+(i+1))},onClick={
                        switchExpanded=false
                        if(!session.operationBusy&&session.pickerTarget==null){clearPicked();pickerScope=null;selected=slot.scope;session.close()}
                    })
                }
            }
        }
        Text(tr("বর্তমান সংযোগ বন্ধ হলে নির্বাচিত স্লটে নিজে সংযোগ করুন।","After the current connection closes, connect the selected slot manually."),style=MaterialTheme.typography.bodySmall)
    }
    var logoutReview by remember(session,state.stage,state.accountId,enabled,session.operationBusy){mutableStateOf(false)}
    if(state.stage==AuthStage.READY){
        OutlinedButton(enabled=enabled&&!session.operationBusy,onClick={logoutReview=true},modifier=Modifier.fillMaxWidth()){
            Text(tr("Telegram লগআউট","Log out of Telegram"))
        }
    }
    if(logoutReview&&state.stage==AuthStage.READY&&enabled&&!session.operationBusy)AlertDialog(
        onDismissRequest={logoutReview=false},
        title={Text(tr("এই অ্যাকাউন্ট থেকে লগআউট?","Log out of this account?"))},
        text={Text(tr("Telegram লগআউট করলে TDLib-এর স্থানীয় session/cache মুছে যাবে। অ্যাপের নিজস্ব ইতিহাস থাকবে। স্লট নিজে থেকে মুক্ত হবে না।","Telegram logout destroys TDLib local session/cache data. App-owned history is retained. The slot is not automatically released."))},
        confirmButton={TextButton(onClick={logoutReview=false;if(session.logout(true))clearPicked()}){Text(tr("লগআউট","Log out"))}},
        dismissButton={TextButton(onClick={logoutReview=false}){Text(tr("বাতিল","Cancel"))}})
    OutlinedButton(enabled=!state.busy&&!session.operationBusy,onClick={input="";CommercialNativeOwner.close()},modifier=Modifier.fillMaxWidth()){
        Text(tr("সংযোগ বন্ধ করুন (লগআউট নয়)","Close connection (not logout)"))
    }
}

private data class OwnerDraftAdmission(val account:Long,val chat:Long,val at:Int,val text:String,val media:OwnerMediaInput?,val prior:java.util.UUID?)

@Composable private fun CommercialOwnedChannelPanel(session:CommercialNativeSession,bn:Boolean,enabled:Boolean,media:OwnerMediaInput?,clearMedia:()->Unit,onMedia:(OwnerMediaInput)->Unit){
    val context=LocalContext.current
    val tr:(String,String)->String={b,e->if(bn)b else e}
    var query by remember(session){mutableStateOf("")}
    var showChannels by remember(session){mutableStateOf(false)}
    var lastSelectedTarget by remember(session){mutableStateOf<Long?>(null)}
    var groupDraftChat by remember(session){mutableStateOf<Long?>(null)}
    var groupDraftText by remember(session){mutableStateOf("")}
    var text by remember(session){mutableStateOf("")}
    var once by remember(session){mutableStateOf(false)}
    var date by remember(session){mutableStateOf("")}
    var receiptsExpanded by remember(session){mutableStateOf(false)}
    var forwardMode by remember(session){mutableStateOf(false)}
    var forwardChoice by remember(session,session.forwardRows){mutableStateOf<ForwardChoice?>(null)}
    var forwardOnce by remember(session){mutableStateOf(false)}
    var forwardDate by remember(session){mutableStateOf("")}
    val forwardAt=if(!forwardOnce)0 else OwnerSchedulePlanner.parseOnce(forwardDate,java.time.ZoneId.systemDefault())
        ?.takeIf{OwnerPostRules.validSchedule(it,System.currentTimeMillis()/1000L)}?.toInt()
    var forwardConfirm by remember(session,forwardChoice,session.destination,enabled,session.operationBusy,forwardMode,forwardOnce,forwardDate){mutableStateOf(false)}
    val available=enabled&&!session.operationBusy&&session.pickerTarget==null
    val permission=session.destination
    val selectedTitle=permission?.let{p->session.channelRows.firstOrNull{it.id==p.chatId}?.title}
    val opBase=when(media?.kind){null->CommercialOperation.TEXT;OwnerMediaKind.PHOTO->CommercialOperation.PHOTO;OwnerMediaKind.VIDEO->CommercialOperation.VIDEO}
    val owned=permission!=null&&CommercialContentRules.permits(permission,permission.accountId,permission.chatId,opBase)
    val parsed=if(!once)0 else OwnerSchedulePlanner.parseOnce(date,java.time.ZoneId.systemDefault())
        ?.takeIf{OwnerPostRules.validSchedule(it,System.currentTimeMillis()/1000L)}?.toInt()
    val privateText=media==null&&permission?.ownedChannel==true&&parsed!=null&&
        CommercialCandidateConfig.privateOwnedTextAllowed(context,permission.chatId,parsed)
    val releaseEnabled=if(media==null)CommercialCandidateConfig.ownedTextEnabled(context)||privateText else CommercialCandidateConfig.ownedMediaEnabled(context)
    val record=session.lastRecord
    var ownedAdmission by remember(session){mutableStateOf<OwnerDraftAdmission?>(null)}
    LaunchedEffect(session.operationBusy,record,ownedAdmission){
        val pending=ownedAdmission?:return@LaunchedEffect
        if(!session.operationBusy){
            if(permission?.chatId==pending.chat&&text==pending.text&&media==pending.media&&parsed==pending.at&&
                CommercialContentRules.confirmedDelivery(pending.account,pending.chat,pending.at,pending.prior,record)){
                text="";clearMedia()
            }
            ownedAdmission=null
        }
    }
    // Invalidate confirmation if any displayed input, permission, or foreground gate changes.
    var confirmation by remember(session,permission,selectedTitle,parsed,text,media,available,releaseEnabled,record){mutableStateOf(false)}
    HorizontalDivider()
    Text(tr("২. গ্রুপ বা চ্যানেল নির্বাচন","2. Select group or channel"),style=MaterialTheme.typography.titleLarge)
    val groupRelease=CommercialCandidateConfig.groupSingleTextEnabled(context)
    Text(if(groupRelease)tr("অনুমোদিত গ্রুপে একটি পোস্ট পর্যালোচনা করে পাঠানো যাবে।","Review and send one authorized group post.") else tr("পরিচিত গ্রুপের অনুমতি দেখা যাবে; এই build-এ প্রেরণ বন্ধ।","Inspect known group permissions; sending is locked in this build."),style=MaterialTheme.typography.bodySmall)
    OutlinedTextField(query,{query=it.take(80)},label={Text(tr("পরিচিত গ্রুপ বা চ্যানেল","Known group or channel"))},singleLine=true,enabled=available,modifier=Modifier.fillMaxWidth())
    OutlinedButton(enabled=available&&LiveChatRules.validSearch(query),onClick={session.findChannels(query)},modifier=Modifier.fillMaxWidth()){
        Text(tr("পরিচিত গ্রুপ ও চ্যানেল খুঁজুন","Find known groups and channels"))
    }
    if(session.operationBusy)LinearProgressIndicator(Modifier.fillMaxWidth())
    val visibleRows=session.channelRows.filter{showChannels||it.kind==LiveChatKind.GROUP}
    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        Checkbox(checked=showChannels,onCheckedChange={showChannels=it},enabled=available)
        Text(tr("চ্যানেলও দেখান","Include channels"))
    }
    if(session.channelRows.isNotEmpty())Text(tr("দৃশ্যমান ফল: ","Visible results: ")+visibleRows.size,style=MaterialTheme.typography.bodySmall)
    visibleRows.forEach{row->
        OutlinedButton(enabled=available,onClick={
            if(lastSelectedTarget!=null&&lastSelectedTarget!=row.id){clearMedia();text="";once=false;date="";ownedAdmission=null}
            lastSelectedTarget=row.id
            if(row.kind!=LiveChatKind.GROUP||groupDraftChat!=row.id){
                groupDraftChat=if(row.kind==LiveChatKind.GROUP)row.id else null
                groupDraftText=""
            }
            session.inspectChannel(row.id)
        },modifier=Modifier.fillMaxWidth()){
            Text(row.title+" · "+if(row.kind==LiveChatKind.GROUP)tr("গ্রুপ","Group")else tr("চ্যানেল","Channel"))
        }
    }
    val selectedGroup=permission!=null&&session.channelRows.any{it.id==permission.chatId&&it.kind==LiveChatKind.GROUP}
    if(permission!=null&&selectedGroup){
        OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(selectedTitle?:permission.chatId.toString(),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                val c=permission.assessment.content
                Text(if(permission.assessment.state==DestinationPermissionState.AVAILABLE)tr("Telegram-এর পোস্ট অনুমতি পাওয়া গেছে","Telegram posting permissions found")else tr("পোস্ট অনুমতি নিশ্চিত নয়","Posting permission unavailable"))
                Text(tr("টেক্সট","Text")+": "+if(c.text)tr("অনুমতি আছে","Allowed")else tr("বন্ধ","Denied"))
                if(c.any()&&!permission.groupManager)Text(tr("অ্যাডমিন হওয়া প্রয়োজন নেই। সদস্যের সংশ্লিষ্ট অনুমতি থাকলে একটি অনুমোদিত পোস্ট পর্যালোচনা করে পাঠাতে পারবেন।","Admin status is not required. Members can review and send one authorized post if the corresponding permission is available."),style=MaterialTheme.typography.bodySmall)
                Text(tr("ছবি","Photo")+": "+if(c.photo)tr("অনুমতি আছে","Allowed")else tr("বন্ধ","Denied"))
                Text(tr("ভিডিও","Video")+": "+if(c.video)tr("অনুমতি আছে","Allowed")else tr("বন্ধ","Denied"))
                Text(if(groupRelease)tr("গ্রুপের নিয়ম বা অ্যাডমিনের সুস্পষ্ট অনুমতি প্রয়োজন। শুধু Telegram-এর অনুমতি যথেষ্ট নয়।","Explicit authorization under group rules or from an administrator is required. Telegram permissions alone are not enough.") else tr("এই build-এ গ্রুপে প্রেরণ বন্ধ।","Group sending is locked in this build."),style=MaterialTheme.typography.bodySmall)
            }
        }
    }
    if(permission!=null&&!selectedGroup){
        OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(tr("নির্বাচিত চ্যানেল","Selected channel"),style=MaterialTheme.typography.labelMedium)
                Text(selectedTitle?.takeIf{it.isNotBlank()}?:permission.chatId.toString(),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                Text(permission.chatId.toString(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if(owned)tr("মালিকানা যাচাই হয়েছে।","Channel ownership verified.") else tr("মালিকানা নিশ্চিত নয়; পোস্ট বন্ধ।","Ownership not confirmed; posting denied."),
                    color=if(owned)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if(selectedGroup&&permission!=null&&permission.forumOwner)
        CommercialOwnedForumPanel(session,bn,permission,available)
    else if(selectedGroup&&permission!=null&&permission.assessment.state==DestinationPermissionState.AVAILABLE)
        CommercialGroupSinglePostPanel(session,bn,permission,selectedTitle.orEmpty(),available,
            if(groupDraftChat==permission.chatId)groupDraftText else "",
            { value-> if(groupDraftChat==permission.chatId)groupDraftText=value },
            media,clearMedia,onMedia)
    CommercialCalendarDraftPanel(session,bn,permission,available)
    fun receiptLabel(state:OwnerPostState)=when(state){
        OwnerPostState.IN_FLIGHT->tr("ফল অনিশ্চিত","Unconfirmed")
        OwnerPostState.SENT->tr("প্রেরণ নিশ্চিত","Send confirmed")
        OwnerPostState.FAILED->tr("প্রেরণ ব্যর্থ","Send failed")
        OwnerPostState.SCHEDULED->tr("শিডিউল জমার রেকর্ড; বর্তমান অবস্থা Telegram-এ দেখুন","Schedule submission receipt; check current state in Telegram")
        OwnerPostState.NOT_DISPATCHED->tr("পাঠানো শুরু হয়নি","Not dispatched")
        OwnerPostState.REVIEWED_UNCERTAIN->tr("পর্যালোচিত, প্রেরণ নিশ্চিত নয়","Reviewed, delivery unconfirmed")
    }
    if(record!=null)Text(tr("সর্বশেষ রেকর্ড: ","Last record: ")+receiptLabel(record.state),style=MaterialTheme.typography.bodyMedium)
    OutlinedButton(enabled=available,onClick={
        if(receiptsExpanded)receiptsExpanded=false
        else{receiptsExpanded=true;session.loadHistory()}
    },modifier=Modifier.fillMaxWidth()){
        Text(if(receiptsExpanded)tr("ইতিহাস লুকান","Hide history")else tr("পোস্টের ইতিহাস","Post history"))
    }
    if(receiptsExpanded){
        if(session.history.isEmpty()&&!session.operationBusy)
            Text(tr("কোনো যাচাইকৃত রেকর্ড দেখানো যাচ্ছে না।","No verified receipts to display."),style=MaterialTheme.typography.bodySmall)
        TextButton(enabled=available,onClick={session.loadHistory()}){Text(tr("হালনাগাদ করুন","Refresh receipts"))}
        session.history.forEach{r->
            OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp)){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text(receiptLabel(r.state),style=MaterialTheme.typography.titleSmall)
                    Text(tr("গন্তব্য: ","Destination: ")+r.chatId+" · "+r.attempt.toString().take(8),style=MaterialTheme.typography.bodySmall)
                    if(r.scheduledAt>0)Text(OwnerSchedulePlanner.display(r.scheduledAt.toLong(),java.time.ZoneId.systemDefault()),style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    var review by remember(session,record){mutableStateOf(false)}
    if(record?.state==OwnerPostState.IN_FLIGHT){
        Text(tr("আগের ফল অনিশ্চিত; নতুন পোস্ট বন্ধ। Telegram-এ যাচাই করুন।","Previous result unconfirmed; new sends blocked. Verify in Telegram."),color=MaterialTheme.colorScheme.error)
        if(session.mayReview()){
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Checkbox(checked=review,onCheckedChange={review=it},enabled=available)
                Text(tr("Telegram-এ যাচাই করেছি; একই পোস্ট আবার পাঠাব না।","I checked Telegram and will not resend the same post."))
            }
            OutlinedButton(enabled=available&&review,onClick={session.reviewUncertain(record,true);review=false}){
                Text(tr("অনিশ্চিত ফল পর্যালোচিত","Mark reviewed, not delivered"))
            }
        }
    }
    if(owned&&permission!=null){
        CommercialSchedulePanel(session,bn,permission.chatId,available){draft->
            text=draft;once=true;date="";forwardMode=false;clearMedia()
        }
    }
    if(owned){
        Text(tr("৩. পোস্টের ধরন","3. Post type"),style=MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=!forwardMode,onClick={forwardMode=false},enabled=available,label={Text(tr("নতুন পোস্ট","New post"))})
            FilterChip(selected=forwardMode,onClick={forwardMode=true},enabled=available,label={Text(tr("ফরোয়ার্ড","Forward"))})
        }
    }
    if(owned&&forwardMode){
        Text(tr("প্রথমে উৎস চ্যানেল নির্বাচন করে পোস্ট দেখুন। তারপর গন্তব্য চ্যানেল খুঁজে নির্বাচন করুন।","Select your source channel and load posts, then search and select your destination."),style=MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled=available,onClick={permission?.let{session.loadForwardSource(it.chatId)}},modifier=Modifier.fillMaxWidth()){
            Text(tr("এই চ্যানেলের সাম্প্রতিক পোস্ট","Recent posts from this channel"))
        }
        if(session.forwardSourceTitle.isNotEmpty()){
            Text(tr("উৎস: ","Source: ")+session.forwardSourceTitle,style=MaterialTheme.typography.titleSmall)
            TextButton(enabled=available,onClick={forwardChoice=null;session.clearForwardSource()}){Text(tr("উৎস সরান","Clear source"))}
            session.forwardRows.forEach{row->
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    RadioButton(selected=forwardChoice==row,onClick={forwardChoice=row},enabled=available)
                    Column(Modifier.weight(1f)){
                        Text(when(row.kind){ForwardKind.TEXT->tr("টেক্সট","Text");ForwardKind.PHOTO->tr("ছবি","Photo");ForwardKind.VIDEO->tr("ভিডিও","Video")})
                        Text(OwnerSchedulePlanner.display(row.date.toLong(),java.time.ZoneId.systemDefault())+" · "+row.messageId,style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Text(tr("মূল উৎস বজায় থাকবে। Telegram অনুমতি না দিলে ফরোয়ার্ড হবে না।","Original attribution is retained. Telegram must allow forwarding."),style=MaterialTheme.typography.bodySmall)
        if(!CommercialCandidateConfig.ownedForwardEnabled(context))Text(tr("ফরোয়ার্ড এখন পরীক্ষাধীন; প্রেরণ বন্ধ।","Forwarding is in acceptance; sending is locked."),style=MaterialTheme.typography.bodySmall)
        val picked=forwardChoice
        if(CommercialCandidateConfig.ownedScheduledForwardEnabled(context)){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=!forwardOnce,onClick={forwardOnce=false},enabled=available,label={Text(tr("এখন","Now"))})
                FilterChip(selected=forwardOnce,onClick={forwardOnce=true},enabled=available,label={Text(tr("একবারের শিডিউল","Once schedule"))})
            }
            if(forwardOnce)OutlinedTextField(forwardDate,{forwardDate=it.take(16)},label={Text("YYYY-MM-DD HH:mm")},
                enabled=available,singleLine=true,isError=forwardAt==null,modifier=Modifier.fillMaxWidth())
            Text(tr("একটি ফরোয়ার্ড, অন্তত ৫ মিনিট পরে ও সর্বোচ্চ ৭ দিনের মধ্যে। পুনরাবৃত্তি নয়।","One forward, 5 minutes to 7 days ahead. No recurring send."),style=MaterialTheme.typography.bodySmall)
        }
        val canForward=picked!=null&&permission!=null&&forwardAt!=null&&CommercialForwardRules.admission(picked,permission.chatId,forwardAt,System.currentTimeMillis()/1000L,permission.ownedChannel,CommercialCandidateConfig.ownedScheduledForwardEnabled(context))&&
            CommercialCandidateConfig.ownedForwardEnabled(context)&&available&&OwnerPostRules.canStart(record)&&
            CommercialContentRules.permits(permission,permission.accountId,permission.chatId,CommercialForwardRules.operation(picked.kind,forwardAt))&&
            CustomerLicenseOwner.permitsOperation(session.scope,CommercialForwardRules.operation(picked.kind,forwardAt))
        Button(enabled=canForward,onClick={forwardConfirm=true},modifier=Modifier.fillMaxWidth()){
            Text(tr("ফরোয়ার্ড পর্যালোচনা","Review forward"))
        }
        if(forwardConfirm&&canForward&&picked!=null&&permission!=null&&forwardAt!=null)AlertDialog(
            onDismissRequest={forwardConfirm=false},
            title={Text(tr("একটি পোস্ট ফরোয়ার্ড করবেন?","Forward one post?"))},
            text={Text(tr("উৎস: ","Source: ")+session.forwardSourceTitle+" · "+picked.messageId+"\n"+tr("গন্তব্য: ","Destination: ")+(selectedTitle?:permission.chatId.toString())+" · "+permission.chatId+"\n"+(if(forwardAt==0)tr("এখন","Now")else OwnerSchedulePlanner.display(forwardAt.toLong(),java.time.ZoneId.systemDefault())))},
            confirmButton={TextButton(onClick={forwardConfirm=false;if(session.postContent(permission.chatId,"",forwardAt,null,true,picked))forwardChoice=null}){Text(tr("নিশ্চিত","Confirm"))}},
            dismissButton={TextButton(onClick={forwardConfirm=false}){Text(tr("বাতিল","Cancel"))}}
        )
    }
    if(owned&&!forwardMode){
        Text(tr("পোস্ট লিখুন ও নিশ্চিত করুন","Compose and confirm"),style=MaterialTheme.typography.titleMedium)
        if(media!=null){Text(tr("বাছাই করা মিডিয়া","Selected media")+" · "+media.kind.name);OutlinedButton(enabled=available,onClick=clearMedia){Text(tr("সরান","Clear"))}}
        val maxLength=if(media==null)OwnerPostRules.MAX_TEXT else 1024
        OutlinedTextField(text,{text=it.take(maxLength)},label={Text(if(media==null)tr("পোস্ট লিখুন","Write post") else tr("ক্যাপশন (ঐচ্ছিক)","Caption (optional)"))},enabled=available,modifier=Modifier.fillMaxWidth(),minLines=3,maxLines=8,
            shape=RoundedCornerShape(16.dp),supportingText={Text(text.length.toString()+" / "+maxLength)})
        Text(tr("পাঠানোর সময়","Delivery time"),style=MaterialTheme.typography.titleSmall)
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=!once,onClick={once=false},enabled=available,label={Text(tr("এখন","Now"))})
            FilterChip(selected=once,onClick={once=true},enabled=available,label={Text(tr("একবার","Once"))})
        }
        if(once)CommercialOnceDateInput(bn,date,{date=it},available)
        if(privateText)Text(tr("ব্যক্তিগত মালিক পরীক্ষা · নির্ধারিত নিজস্ব চ্যানেলে এখন বা একবার টেক্সট পোস্ট।","Private owner acceptance · one immediate or once-scheduled text post to the pinned owned channel."),style=MaterialTheme.typography.bodySmall)
        if(!releaseEnabled)Text(tr("চ্যানেল যাচাই ও পোস্ট প্রস্তুতি মাত্র; এই build-এ প্রেরণ বন্ধ।","Channel verification and preparation only; sending is locked in this build."),style=MaterialTheme.typography.bodySmall)
        val op=when(media?.kind){
            null->CommercialTextRules.operation(parsed?:0)
            OwnerMediaKind.PHOTO->if(once)CommercialOperation.ONCE_PHOTO else CommercialOperation.PHOTO
            OwnerMediaKind.VIDEO->if(once)CommercialOperation.ONCE_VIDEO else CommercialOperation.VIDEO
        }
        Button(enabled=available&&releaseEnabled&&parsed!=null&&CommercialContentRules.valid(text,op,parsed,System.currentTimeMillis()/1000L)&&
            record?.state!=OwnerPostState.IN_FLIGHT&&CustomerLicenseOwner.permitsOperation(session.scope,op),
            onClick={confirmation=true},modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(16.dp)){Text(tr("পোস্ট পর্যালোচনা করুন","Review post"))}
        if(confirmation&&available&&releaseEnabled&&permission!=null&&parsed!=null&&
            record?.state!=OwnerPostState.IN_FLIGHT&&CustomerLicenseOwner.permitsOperation(session.scope,op))AlertDialog(
            onDismissRequest={confirmation=false},
            title={Text(tr("একটি পোস্ট পাঠাবেন?","Send one post?"))},
            text={Text(tr("চ্যানেল: ","Channel: ")+(selectedTitle?.takeIf{it.isNotBlank()}?:permission.chatId.toString())+" · "+permission.chatId+"\n"+(media?.kind?.name?:"TEXT")+"\n"+(if(parsed==0)tr("এখন","Now") else OwnerSchedulePlanner.display(parsed.toLong(),java.time.ZoneId.systemDefault()))+"\n"+text)},
            confirmButton={TextButton(onClick={
                confirmation=false
                if(CommercialContentRules.valid(text,op,parsed,System.currentTimeMillis()/1000L)&&
                    CustomerLicenseOwner.permitsOperation(session.scope,op)){
                    val prior=session.lastRecord?.attempt
                    if(session.postContent(permission.chatId,text,parsed,media,true))ownedAdmission=OwnerDraftAdmission(permission.accountId,permission.chatId,parsed,text,media,prior)
                }
            }){Text(tr("নিশ্চিত","Confirm"))}},
            dismissButton={TextButton(onClick={confirmation=false}){Text(tr("বাতিল","Cancel"))}}
        )
    }
    if(session.operationNotice=="UNCONFIRMED")Text(tr(
        "ফল নিশ্চিত নয়। রেকর্ড পুনরায় পড়ুন এবং Telegram-এ যাচাই করুন; একই পোস্ট আবার পাঠাবেন না।",
        "Result unconfirmed. Reload receipts and check Telegram; do not resend the same post."),color=MaterialTheme.colorScheme.error)
    else if(session.operationNotice.isNotEmpty()){
        val label=OwnerPostState.entries.firstOrNull{it.name==session.operationNotice||it==OwnerPostState.REVIEWED_UNCERTAIN&&session.operationNotice=="REVIEWED_UNCERTAIN"}
        Text(label?.let{receiptLabel(it)}?:tr("রেকর্ড যাচাই করুন","Check receipts"),style=MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun CommercialOwnedForumPanel(session:CommercialNativeSession,bn:Boolean,permission:LiveDestinationPermission,enabled:Boolean){
    val context=LocalContext.current
    val tr:(String,String)->String={b,e->if(bn)b else e}
    val rows=session.forumTopics
    var picked by remember(session,permission,rows){mutableStateOf<OwnedForumTopic?>(null)}
    var body by remember(session,permission.chatId,picked){mutableStateOf("")}
    var confirm by remember(session,picked,body,enabled,session.lastRecord){mutableStateOf(false)}
    val topic=picked
    Text(tr("নিজস্ব ফোরাম টপিক","Owned forum topic"),style=MaterialTheme.typography.titleMedium)
    Text(tr("শুধু খোলা টপিকে একটি টেক্সট; স্বয়ংক্রিয় বা শিডিউল পোস্ট নয়।","One text in an open topic; no automatic or scheduled group posting."),style=MaterialTheme.typography.bodySmall)
    OutlinedButton(enabled=enabled,onClick={session.loadForumTopics(permission.chatId)},modifier=Modifier.fillMaxWidth()){
        Text(tr("খোলা টপিক দেখুন","View open topics"))
    }
    rows.forEach{row->
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            RadioButton(selected=topic==row,onClick={picked=row},enabled=enabled)
            Text(row.title+" · "+row.topicId)
        }
    }
    if(topic!=null){
        OutlinedTextField(body,{body=it.take(OwnerPostRules.MAX_TEXT)},label={Text(tr("পোস্ট লিখুন","Write post"))},
            enabled=enabled,modifier=Modifier.fillMaxWidth())
        val allowed=enabled&&topic in rows&&CommercialCandidateConfig.groupSingleTextEnabled(context)&&
            OwnedForumRules.permits(permission,permission.accountId,permission.chatId,topic,true)&&
            OwnerPostRules.validText(body)&&OwnerPostRules.canStart(session.lastRecord)&&
            CustomerLicenseOwner.permitsOperation(session.scope,CommercialOperation.TEXT)
        Button(enabled=allowed,onClick={confirm=true},modifier=Modifier.fillMaxWidth()){Text(tr("টপিক পোস্ট পর্যালোচনা","Review topic post"))}
        if(confirm&&allowed)AlertDialog(onDismissRequest={confirm=false},
            title={Text(tr("নির্বাচিত টপিকে পাঠাবেন?","Send to selected topic?"))},
            text={Text(topic.title+" · "+topic.topicId+"\n"+body)},
            confirmButton={TextButton(onClick={confirm=false;if(session.postContent(permission.chatId,body,0,null,true,groupConsent=true,forumTopic=topic))picked=null}){Text(tr("নিশ্চিত","Confirm"))}},
            dismissButton={TextButton(onClick={confirm=false}){Text(tr("বাতিল","Cancel"))}})
    }
}

@Composable private fun CommercialSchedulePanel(session:CommercialNativeSession,bn:Boolean,chat:Long,enabled:Boolean,applyDraft:(String)->Unit){
    val context=LocalContext.current
    val tr:(String,String)->String={b,e->if(bn)b else e}
    val snapshot=session.scheduledSnapshot?.takeIf{it.chatId==chat}
    var target by remember(session,chat,snapshot,enabled){mutableStateOf<OwnerScheduledRow?>(null)}
    var cancel by remember(session,chat){mutableStateOf(false)}
    var newTime by remember(session,chat){mutableStateOf("")}
    val zone=java.time.ZoneId.systemDefault()
    val allowed=CommercialCandidateConfig.ownedScheduleControlEnabled(context)||
        CommercialCandidateConfig.privateOwnedScheduleAllowed(context,chat)
    Text(tr("নির্ধারিত পোস্ট","Scheduled posts"),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
    OutlinedButton(enabled=enabled,onClick={session.loadScheduled(chat)},modifier=Modifier.fillMaxWidth()){
        Text(tr("Telegram শিডিউল দেখুন","View Telegram schedules"))
    }
    session.scheduleOutcome?.let{result->
        Text(when(result){
            ScheduleControlOutcome.UPDATED->tr("নতুন সময় Telegram তালিকায় নিশ্চিত।","New time confirmed in Telegram.")
            ScheduleControlOutcome.CANCEL_ACKNOWLEDGED->tr("বাতিল গৃহীত; প্রকাশিত হয়েছে কি না Telegram-এ যাচাই করুন।","Cancellation acknowledged; check Telegram for publication.")
            ScheduleControlOutcome.UNCONFIRMED->tr("ফল অনিশ্চিত। আবার কাজ করার আগে Telegram-এ যাচাই করুন।","Unconfirmed. Inspect Telegram before another action.")
        },style=MaterialTheme.typography.bodySmall)
    }
    if(snapshot!=null){
        if(snapshot.partial)Text(tr("সীমিত তালিকা; সব শিডিউল দেখা যাচ্ছে না।","Partial list; not all schedules are shown."),style=MaterialTheme.typography.bodySmall)
        if(snapshot.rows.isEmpty())Text(tr("এই তালিকায় কোনো শিডিউল নেই।","No schedules in this result."))
        snapshot.rows.forEach{row->
            val time=OwnerSchedulePlanner.display(row.sendAt.toLong(),zone)
            val eligible=!snapshot.partial&&OwnerScheduleControl.eligible(snapshot.accountId,chat,row,session.history,System.currentTimeMillis()/1000L)
            OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp)){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text(time,style=MaterialTheme.typography.titleMedium)
                    Text("ID "+row.messageId+if(row.repeatSeconds>0)tr(" · পুনরাবৃত্তি"," · Recurring")else "",style=MaterialTheme.typography.bodySmall)
                    if(eligible){
                        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            TextButton(enabled=enabled&&allowed,onClick={target=row;cancel=false;newTime=time}){Text(tr("সময় বদল","Edit time"))}
                            TextButton(enabled=enabled&&allowed,onClick={target=row;cancel=true}){Text(tr("বাতিল","Cancel"))}
                        }
                        TextButton(enabled=enabled,onClick={session.prepareScheduleDraft(chat,row)}){Text(tr("টেক্সট ডুপ্লিকেট (ড্রাফট)","Duplicate text (draft)"))}
                    }
                }
            }
        }
        if(!allowed)Text(tr("Edit/Cancel বাস্তব যাচাই পর্যন্ত বন্ধ।","Edit/Cancel locked until live acceptance."),style=MaterialTheme.typography.bodySmall)
    }
    target?.let{row->
        val at=OwnerSchedulePlanner.parseOnce(newTime,zone)?.takeIf{it in 1..Int.MAX_VALUE.toLong()}?.toInt()
        val now=System.currentTimeMillis()/1000L
        val valid=cancel||(at!=null&&snapshot!=null&&OwnerScheduleControl.validNewTime(row,at,now)&&OwnerScheduleControl.noTimeConflict(snapshot,row.messageId,at))
        AlertDialog(onDismissRequest={target=null},
            title={Text(if(cancel)tr("শিডিউল বাতিল করবেন?","Cancel schedule?")else tr("বর্তমান সময় প্রতিস্থাপন?","Replace current time?"))},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("ID "+row.messageId)
                if(!cancel)OutlinedTextField(newTime,{newTime=it.take(16)},label={Text("YYYY-MM-DD HH:mm")},singleLine=true,isError=!valid)
                Text(if(cancel)tr("ইতিমধ্যে প্রকাশিত হলে বাতিল নিশ্চিত নয়।","Cancellation is not guaranteed if already published.")else tr("এই পোস্টের সময়ই বদলাবে, নতুন পোস্ট তৈরি হবে না।","Changes this entry only, without creating a new post."))
            }},
            confirmButton={TextButton(enabled=enabled&&allowed&&valid,onClick={target=null;session.controlScheduled(chat,row,if(cancel)null else at,true)}){Text(tr("নিশ্চিত","Confirm"))}},
            dismissButton={TextButton(onClick={target=null}){Text(tr("ফিরুন","Back"))}})
    }
    session.duplicateDraft?.let{draft->
        AlertDialog(onDismissRequest={session.clearDuplicateDraft()},title={Text(tr("নতুন ড্রাফট তৈরি?","Create a new draft?"))},
            text={Text(tr("এটি বর্তমান composer-এর খসড়া প্রতিস্থাপন করবে। পুরোনো শিডিউল অক্ষত থাকবে; নতুন সময় ও অনুমোদন ছাড়া কিছু পাঠানো হবে না।","This replaces the composer draft. The original schedule stays unchanged; nothing sends without a new time and confirmation."))},
            confirmButton={TextButton(enabled=enabled,onClick={applyDraft(draft);session.clearDuplicateDraft()}){Text(tr("ড্রাফট ব্যবহার","Use draft"))}},
            dismissButton={TextButton(onClick={session.clearDuplicateDraft()}){Text(tr("বাতিল","Cancel"))}})
    }
}

/** A local calendar helper, not a repeat job or a background sender. */
@Composable private fun CommercialOnceDateInput(bn:Boolean,date:String,setDate:(String)->Unit,enabled:Boolean){
    val tr:(String,String)->String={b,e->if(bn)b else e}
    val zone=java.time.ZoneId.systemDefault()
    var planner by remember{mutableStateOf(false)}
    var weekly by remember{mutableStateOf(false)}
    var day by remember{mutableStateOf(java.time.DayOfWeek.MONDAY)}
    var time by remember{mutableStateOf("")}
    var menu by remember{mutableStateOf(false)}
    var invalid by remember{mutableStateOf(false)}
    val days=listOf(tr("সোমবার","Mon"),tr("মঙ্গলবার","Tue"),tr("বুধবার","Wed"),tr("বৃহস্পতিবার","Thu"),tr("শুক্রবার","Fri"),tr("শনিবার","Sat"),tr("রবিবার","Sun"))
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        listOf(15 to tr("১৫ মিনিট পরে","In 15 min"),60 to tr("১ ঘণ্টা পরে","In 1 hour")).forEach{(minutes,label)->
            OutlinedButton(enabled=enabled,onClick={OwnerSchedulePlanner.suggestedOnce(System.currentTimeMillis()/1000L,minutes,zone)?.let(setDate)},modifier=Modifier.weight(1f)){Text(label)}
        }
    }
    OutlinedTextField(date,{setDate(it.take(16))},label={Text("YYYY-MM-DD HH:mm")},singleLine=true,enabled=enabled,modifier=Modifier.fillMaxWidth(),
        isError=date.isNotBlank()&&OwnerSchedulePlanner.parseOnce(date,zone)?.let{OwnerPostRules.validSchedule(it,System.currentTimeMillis()/1000L)}!=true)
    Text(tr("সময় অঞ্চল: ","Time zone: ")+zone.id+" · "+tr("৫ মিনিট থেকে ৭ দিন","5 minutes to 7 days"),style=MaterialTheme.typography.bodySmall)
    TextButton(enabled=enabled,onClick={planner=!planner}){Text(if(planner)tr("ক্যালেন্ডার বন্ধ","Close planner")else tr("Daily / Weekly সময় বাছাই","Daily / Weekly date helper"))}
    if(planner){
        OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp)){
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(tr("শুধু পরবর্তী একটি তারিখ। স্বয়ংক্রিয় পুনরাবৃত্তি নয়। Telegram-এর নিজস্ব Repeat-এর জন্য Premium প্রয়োজন।","Select one next date only. No automatic repeat. Native Telegram repeat requires Premium."),style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilterChip(selected=!weekly,onClick={weekly=false;invalid=false},enabled=enabled,label={Text(tr("দৈনিক সময়","Daily time"))})
                    FilterChip(selected=weekly,onClick={weekly=true;invalid=false},enabled=enabled,label={Text(tr("সাপ্তাহিক সময়","Weekly time"))})
                }
                if(weekly)Box{
                    OutlinedButton(enabled=enabled,onClick={menu=true},modifier=Modifier.fillMaxWidth()){Text(days[day.value-1])}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        java.time.DayOfWeek.values().forEach{d->DropdownMenuItem(text={Text(days[d.value-1])},onClick={day=d;menu=false;invalid=false})}
                    }
                }
                OutlinedTextField(time,{time=it.take(5);invalid=false},label={Text("HH:mm")},singleLine=true,enabled=enabled,isError=invalid,modifier=Modifier.fillMaxWidth())
                if(invalid)Text(tr("৭ দিনের মধ্যে বৈধ সময় পাওয়া যায়নি।","No valid date within seven days."),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                Button(enabled=enabled,onClick={
                    val next=OwnerSchedulePlanner.nextDate(time,if(weekly)day else null,System.currentTimeMillis()/1000L,zone)
                    if(next==null)invalid=true else{setDate(next);invalid=false;planner=false}
                },modifier=Modifier.fillMaxWidth()){Text(tr("পরবর্তী একটি তারিখ ব্যবহার করুন","Use next single date"))}
            }
        }
    }
}

/** Local-only calendar drafts. No content persistence, worker, or dispatch. */
@Composable private fun CommercialCalendarDraftPanel(session:CommercialNativeSession,bn:Boolean,permission:LiveDestinationPermission?,enabled:Boolean){
    val tr:(String,String)->String={b,e->if(bn)b else e}
    var open by remember(session){mutableStateOf(false)}
    val context=LocalContext.current
    val draft=session.calendarDraft
    var reminderMessage by remember(session,draft){mutableStateOf("")}
    var armed by remember(session,draft,open){mutableStateOf(draft!=null&&CalendarReviewJobs.isArmed(context,draft))}
    val requestNotifications=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        reminderMessage=if(granted)tr("অনুমতি দেওয়া হয়েছে। আবার চালু করুন চাপুন।","Permission granted. Tap enable again.")else tr("নোটিফিকেশন অনুমতি নেই।","Notification permission denied.")
    }
    var edit by remember(session,draft,permission?.chatId,enabled){mutableStateOf(false)}
    var pendingState by remember(session,draft,enabled){mutableStateOf<HybridDraftState?>(null)}
    TextButton(enabled=enabled,onClick={open=!open;if(open)session.loadCalendarDraft()}){
        Text(if(open)tr("ক্যালেন্ডার ড্রাফট লুকান","Hide calendar draft")else tr("Daily / Weekly ক্যালেন্ডার ড্রাফট","Daily / Weekly calendar draft"))
    }
    if(!open)return
    OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp)){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(tr("শুধু পরিকল্পনা · স্বয়ংক্রিয় প্রেরণ বন্ধ","Planning only · automatic sending off"),style=MaterialTheme.typography.titleSmall)
            TextButton(enabled=enabled,onClick={session.loadCalendarDraft()}){Text(tr("সংরক্ষিত ড্রাফট পড়ুন","Reload saved draft"))}
            if(session.calendarLoaded){
                if(draft==null)Text(tr("কোনো সংরক্ষিত ড্রাফট নেই।","No saved draft."))
                else{
                    val p=draft.plan
                    Text(when(draft.state){HybridDraftState.DRAFT->tr("ড্রাফট","Draft");HybridDraftState.PAUSED->tr("স্থগিত","Paused");HybridDraftState.CANCELLED->tr("বাতিল","Cancelled")})
                    Text(tr("গন্তব্য ID: ","Destination ID: ")+p.chatId)
                    Text((if(p.cadence==HybridCadence.DAILY)tr("দৈনিক","Daily")else tr("সাপ্তাহিক","Weekly")+" · "+p.weekday.toString())+" · "+p.time+" · "+p.zone.id,style=MaterialTheme.typography.bodySmall)
                    if(p.startAt>1L)Text(tr("প্রথম সময়: ","First date: ")+OwnerSchedulePlanner.display(p.startAt,p.zone),style=MaterialTheme.typography.bodySmall)
                    Text(tr("শেষ সময়: ","End: ")+OwnerSchedulePlanner.display(p.endAt,p.zone),style=MaterialTheme.typography.bodySmall)
                    if(draft.state==HybridDraftState.DRAFT&&p.startAt>1L){
                        val nextReview=CalendarReviewRules.nextReviewDate(p,System.currentTimeMillis()/1000L)
                        Text(if(nextReview!=null)tr("পরবর্তী পর্যালোচনা: ","Next review: ")+OwnerSchedulePlanner.display(nextReview,p.zone) else tr("আর কোনো ভবিষ্যৎ পর্যালোচনা নেই।","No future review remains."),style=MaterialTheme.typography.bodySmall)
                        Text(if(armed)tr("রিমাইন্ডার চালু","Reminder armed")else tr("রিমাইন্ডার বন্ধ","Reminder off"),style=MaterialTheme.typography.bodySmall)
                        Text(tr("একটি স্থানীয় রিমাইন্ডার পরিকল্পনা। Android দেরি করতে পারে। Telegram-এ স্বয়ংক্রিয় পোস্ট নয়।","One local reminder plan. Android may delay reminders. No automatic Telegram posting."),style=MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled=enabled&&nextReview!=null&&!armed,onClick={
                            if(android.os.Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                                requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            }else{
                                reminderMessage=when{
                                    CalendarReviewJobs.hasOtherPlan(context,draft)->tr("অন্য পরিকল্পনার রিমাইন্ডার চালু আছে। আগে সেটি বন্ধ করুন।","Another plan has reminders. Disable that plan first.")
                                    CalendarReviewJobs.arm(context,draft,bn)->tr("রিমাইন্ডার চালু","Reminder enabled")
                                    else->tr("চালু হয়নি; ফোনের Notification Settings ও মেয়াদ দেখুন।","Not enabled; check phone notification settings and dates.")
                                }
                                armed=CalendarReviewJobs.isArmed(context,draft)
                            }
                        },modifier=Modifier.fillMaxWidth()){Text(tr("এই পরিকল্পনার রিমাইন্ডার চালু","Enable reminders for this plan"))}
                        TextButton(enabled=enabled&&armed,onClick={
                            CalendarReviewJobs.cancelMatching(context,draft)
                            armed=CalendarReviewJobs.isArmed(context,draft)
                            reminderMessage=if(armed)tr("বন্ধ নিশ্চিত নয়","Disable not confirmed")else tr("এই পরিকল্পনার রিমাইন্ডার বন্ধ","Reminders off for this plan")
                        }){
                            Text(tr("রিমাইন্ডার বন্ধ করুন","Disable reminders"))
                        }
                        if(reminderMessage.isNotEmpty())Text(reminderMessage,style=MaterialTheme.typography.bodySmall)
                    }
                    if(draft.state!=HybridDraftState.CANCELLED){
                        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            TextButton(enabled=enabled,onClick={pendingState=if(draft.state==HybridDraftState.PAUSED)HybridDraftState.DRAFT else HybridDraftState.PAUSED}){Text(if(draft.state==HybridDraftState.PAUSED)tr("ড্রাফটে ফেরান","Return to draft")else tr("স্থগিত","Pause"))}
                            TextButton(enabled=enabled,onClick={pendingState=HybridDraftState.CANCELLED}){Text(tr("বাতিল","Cancel"))}
                        }
                    }
                }
                val canEdit=permission!=null&&permission.assessment.state==DestinationPermissionState.AVAILABLE&&
                    (draft==null||draft.state==HybridDraftState.CANCELLED||draft.plan.chatId==permission.chatId)
                Button(enabled=enabled&&canEdit,onClick={edit=true},modifier=Modifier.fillMaxWidth()){
                    Text(if(draft==null||draft.state==HybridDraftState.CANCELLED)tr("নতুন ড্রাফট","New draft")else tr("পরিকল্পনা সম্পাদনা","Edit plan"))
                }
            }
        }
    }
    pendingState?.let{state->
        if(draft!=null)AlertDialog(onDismissRequest={pendingState=null},title={Text(tr("ড্রাফটের অবস্থা পরিবর্তন?","Change draft state?"))},
            text={Text(tr("শুধু স্থানীয় ড্রাফট পরিবর্তিত হবে। Telegram-এর কোনো শিডিউল বাতিল বা পরিবর্তিত হবে না।","Only the local draft changes. No Telegram schedule is cancelled or modified."))},
            confirmButton={TextButton(enabled=enabled,onClick={pendingState=null;session.changeCalendarDraft(draft,state)}){Text(tr("নিশ্চিত","Confirm"))}},
            dismissButton={TextButton(onClick={pendingState=null}){Text(tr("ফিরুন","Back"))}})
    }
    if(edit&&permission!=null){
        val prior=draft?.plan
        val zone=java.time.ZoneId.systemDefault()
        var weekly by remember{mutableStateOf(prior?.cadence==HybridCadence.WEEKLY)}
        var date by remember{mutableStateOf(prior?.takeIf{draft?.state!=HybridDraftState.CANCELLED}?.let{
            HybridSchedulerRules.nextCalendarDate(it,System.currentTimeMillis()/1000L)?.let{at->OwnerSchedulePlanner.display(at,zone)}
        }?:"")}
        var end by remember{mutableStateOf(prior?.takeIf{draft?.state!=HybridDraftState.CANCELLED}?.let{OwnerSchedulePlanner.display(it.endAt,zone)}?:"")}
        val now=System.currentTimeMillis()/1000L
        val at=OwnerSchedulePlanner.parseOnce(date,zone)
        val until=OwnerSchedulePlanner.parseOnce(end,zone)
        val valid=at!=null&&until!=null&&OwnerPostRules.validSchedule(at,now)&&until>=at&&until-now<=30L*86400L
        AlertDialog(onDismissRequest={edit=false},
            title={Text(tr("ক্যালেন্ডার পরিকল্পনা","Calendar plan"))},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(tr("গন্তব্য ID: ","Destination ID: ")+permission.chatId)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilterChip(selected=!weekly,onClick={weekly=false},label={Text(tr("দৈনিক","Daily"))})
                    FilterChip(selected=weekly,onClick={weekly=true},label={Text(tr("সাপ্তাহিক","Weekly"))})
                }
                Text(tr("পরবর্তী তারিখ ও সময়","Next date and time"),style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(date,{date=it.take(16)},label={Text("YYYY-MM-DD HH:mm")},singleLine=true,modifier=Modifier.fillMaxWidth())
                Text(tr("শেষ সময় · সর্বোচ্চ ৩০ দিন","End time · maximum 30 days"),style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(end,{end=it.take(16)},label={Text("YYYY-MM-DD HH:mm")},singleLine=true,modifier=Modifier.fillMaxWidth())
                Text(zone.id+" · "+tr("কোনো পোস্ট পাঠানো হবে না।","No post will be sent."),style=MaterialTheme.typography.bodySmall)
            }},
            confirmButton={TextButton(enabled=enabled&&valid,onClick={edit=false;session.saveCalendarDraft(permission.chatId,weekly,date,end,draft)}){Text(tr("সংরক্ষণ","Save draft"))}},
            dismissButton={TextButton(onClick={edit=false}){Text(tr("বাতিল","Cancel"))}})
    }
}

/** Explicit one-at-a-time reviewed group post with content-specific member permissions.
 * No scheduling, batch, forwarding or background send. */
@Composable private fun CommercialGroupSinglePostPanel(session:CommercialNativeSession,bn:Boolean,p:LiveDestinationPermission,title:String,enabled:Boolean,text:String,onText:(String)->Unit,media:OwnerMediaInput?,clearMedia:()->Unit,onMedia:(OwnerMediaInput)->Unit){
    val context=LocalContext.current
    val tr:(String,String)->String={b,e->if(bn)b else e}
    var admitted by remember(session,p.accountId,p.chatId){mutableStateOf<Triple<String,OwnerMediaInput?,java.util.UUID?>?>(null)}
    // Admission is not delivery. Keep the draft in the parent on inspection/dispatch errors.
    LaunchedEffect(session.operationBusy,session.lastRecord,admitted){
        val pending=admitted?:return@LaunchedEffect
        if(!session.operationBusy){
            if(text==pending.first&&media==pending.second&&GroupSinglePostRules.confirmedDelivery(p.accountId,p.chatId,pending.third,session.lastRecord)){
                onText("");clearMedia()
            }
            admitted=null
        }
    }
    var consent by remember(session,p,text,media,enabled){mutableStateOf(false)}
    var review by remember(session,p,text,media,consent,enabled,session.lastRecord){mutableStateOf(false)}
    val mediaRelease=CommercialCandidateConfig.groupSingleMediaEnabled(context)
    val photoPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){ uri->
        if(session.finishMediaPicker(p.chatId)&&uri?.scheme=="content")onMedia(OwnerMediaInput(uri,OwnerMediaKind.PHOTO))
    }
    val videoPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){ uri->
        if(session.finishMediaPicker(p.chatId)&&uri?.scheme=="content")onMedia(OwnerMediaInput(uri,OwnerMediaKind.VIDEO))
    }
    val release=CommercialCandidateConfig.groupSingleTextEnabled(context)
    val operation=when(media?.kind){null->CommercialOperation.TEXT;OwnerMediaKind.PHOTO->CommercialOperation.PHOTO;OwnerMediaKind.VIDEO->CommercialOperation.VIDEO}
    val limit=if(media==null)OwnerPostRules.MAX_TEXT else OwnerMediaRules.CAPTION_MAX
    val canReview=enabled&&release&&consent&&CommercialContentRules.valid(text,operation,0,System.currentTimeMillis()/1000L)&&OwnerPostRules.canStart(session.lastRecord)&&
        GroupSinglePostRules.permits(p,p.accountId,p.chatId,consent,operation,mediaRelease)&&CustomerLicenseOwner.permitsOperation(session.scope,operation)
    OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp)){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(tr("একটি গ্রুপ পোস্ট","Single group post"),style=MaterialTheme.typography.titleMedium)
            if(mediaRelease){
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton(enabled=enabled&&p.assessment.content.photo,onClick={if(session.prepareMediaPicker(p.chatId)){try{photoPicker.launch("image/*")}catch(_:Exception){session.finishMediaPicker(p.chatId)}}},modifier=Modifier.weight(1f)){Text(tr("ছবি বাছাই","Choose photo"))}
                    OutlinedButton(enabled=enabled&&p.assessment.content.video,onClick={if(session.prepareMediaPicker(p.chatId)){try{videoPicker.launch("video/mp4")}catch(_:Exception){session.finishMediaPicker(p.chatId)}}},modifier=Modifier.weight(1f)){Text(tr("ভিডিও বাছাই","Choose video"))}
                }
            }
            if(media!=null){
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Text(if(media.kind==OwnerMediaKind.PHOTO)tr("ছবি নির্বাচিত","Photo selected")else tr("ভিডিও নির্বাচিত","Video selected"),modifier=Modifier.weight(1f))
                    TextButton(enabled=enabled,onClick=clearMedia){Text(tr("সরান","Clear"))}
                }
                if(!mediaRelease)Text(tr("এই বিল্ডে মিডিয়া বন্ধ।","Media is locked in this build."),style=MaterialTheme.typography.bodySmall)
                else if(!GroupSinglePostRules.permits(p,p.accountId,p.chatId,true,operation,mediaRelease))
                    Text(tr("এই গ্রুপে নির্বাচিত মিডিয়া পাঠানোর অনুমতি নেই।","The selected media type is not permitted in this group."),style=MaterialTheme.typography.bodySmall)
            }else if(mediaRelease){
                Text(tr("ফাইল বাছার জন্য সর্বোচ্চ ৯০ সেকেন্ড। অনুমতি বা সময় শেষ হলে পুনঃসংযোগ করুন।","Up to 90 seconds to choose a file. Reconnect if authorization or time expires."),style=MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(text,{onText(it.take(limit))},label={Text(if(media==null)tr("পোস্ট লিখুন","Write post")else tr("ক্যাপশন (ঐচ্ছিক)","Caption (optional)"))},modifier=Modifier.fillMaxWidth(),enabled=enabled,minLines=3,maxLines=6)
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Checkbox(checked=consent,onCheckedChange={consent=it},enabled=enabled)
                Text(tr("গ্রুপের নিয়ম বা অ্যাডমিনের সুস্পষ্ট অনুমতিতে এই নির্দিষ্ট পোস্ট প্রকাশ করা যাবে।","The group rules or an administrator explicitly authorize this specific post."),style=MaterialTheme.typography.bodySmall)
            }
            if(!release)Text(tr("বাস্তব যাচাই পর্যন্ত প্রেরণ বন্ধ।","Sending locked until live acceptance."),style=MaterialTheme.typography.bodySmall)
            else Text(tr("একবারে একটি পোস্ট। কোনো স্বয়ংক্রিয় বা পুনরাবৃত্ত প্রেরণ নয়।","One post at a time. No automatic or repeated sending."),style=MaterialTheme.typography.bodySmall)
            Button(enabled=canReview,onClick={review=true},modifier=Modifier.fillMaxWidth()){Text(tr("পোস্ট পর্যালোচনা","Review post"))}
        }
    }
    if(review&&canReview)AlertDialog(onDismissRequest={review=false},title={Text(tr("এই গ্রুপে একটি পোস্ট?","Send one post to this group?"))},
        text={Text(title+" · "+p.chatId+"\n"+(media?.kind?.name?:"TEXT")+"\n"+text)},
        confirmButton={TextButton(onClick={
            review=false
            val prior=session.lastRecord?.attempt
            if(session.postContent(p.chatId,text,0,media,true,groupConsent=consent)){
                admitted=Triple(text,media,prior)
                consent=false
            }
        }){Text(tr("নিশ্চিত","Confirm"))}},
        dismissButton={TextButton(onClick={review=false}){Text(tr("বাতিল","Cancel"))}})
}
