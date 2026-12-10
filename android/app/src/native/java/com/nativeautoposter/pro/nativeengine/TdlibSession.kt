package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID
import com.nativeautoposter.pro.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi

/** Compiled only with the pinned official generated Java/JNI. No real UI is enabled in Batch 01. */
internal class TdlibSession(private val context: Context, private val slot:UUID=OwnerSlotRules.LEGACY,
                            private val catalog:OwnerSlotStore?=null, private val restoreOnStart:Boolean=false, private val publish: (AuthSnapshot) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val gate = AuthGate()
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var closeWatch: Runnable? = null
    private var logoutObserved = false
    private var closureKind = "NONE"
    private var pendingConfig: SavedApiConfig? = null
    private var configurationStatus = "NONE"
    private var restoreAttempted=false
    private var restoringConfig=false
    private var listedDestinations: Set<Long> = emptySet()
    private var readBusy = false
    private var posting = false
    private var attemptStartedThisConnection=false
    private val journal=OwnerPostJournal(context,slot)
    private data class SendReceipt(val oldId:Long,val state:OwnerPostState,val finalId:Long)
    private class SendWatch(val chat:Long,val scheduledAt:Int) {
        var temporaryId:Long?=null
        val early=LinkedHashMap<Long,SendReceipt>()
        val done=CompletableDeferred<SendReceipt>()
        fun accept(receipt:SendReceipt) {
            if(temporaryId==receipt.oldId) done.complete(receipt)
            else if(temporaryId==null && early.size<16) early[receipt.oldId]=receipt
        }
        fun match(id:Long) { temporaryId=id;early[id]?.let {done.complete(it)};early.clear() }
    }
    private var sendWatch:SendWatch?=null
    private val vault = NativeVault(context,OwnerSlotRules.scope(slot))
    private var client: Client? = null
    private var nextResendAt = Long.MAX_VALUE
    private var canResend = false
    private var delivery = "UNKNOWN"
    private var epoch = 0L
    private fun checkThread() = check(Looper.myLooper() == Looper.getMainLooper())
    private fun emit() = publish(gate.state.copy(busy=gate.state.busy || restoringConfig))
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
        check(client == null && owner == null && catalog!=null)
        gate.reset(); logoutObserved = false; closureKind = "NONE"; pendingConfig=null; configurationStatus="NONE"; restoreAttempted=false; restoringConfig=false; emit()
        configureLogging()
        owner = this
        val current = ++epoch
        try { client = Client.create({ update -> main.post { if (epoch == current) onUpdate(update) } },
            { main.post { if (epoch == current) { gate.update(AuthStage.BLOCKED); emit() } } },
            { main.post { if (epoch == current) { gate.update(AuthStage.BLOCKED); emit() } } })
        } catch (e: Exception) { owner = null; gate.update(AuthStage.BLOCKED); emit(); throw e }
    }
    private fun onUpdate(value: TdApi.Object) {
        if(value is TdApi.UpdateMessageSendSucceeded) {
            val watch=sendWatch
            if(watch!=null && value.message.chatId==watch.chat && value.message.isOutgoing && matchesSchedule(value.message,watch.scheduledAt) && value.message.sendingState==null && value.message.id!=0L)
                watch.accept(SendReceipt(value.oldMessageId,if(watch.scheduledAt>0)OwnerPostState.SCHEDULED else OwnerPostState.SENT,value.message.id))
            return
        }
        if(value is TdApi.UpdateMessageSendFailed) {
            val watch=sendWatch
            if(watch!=null && value.message.chatId==watch.chat && value.message.isOutgoing)
                watch.accept(SendReceipt(value.oldMessageId,OwnerPostState.FAILED,0))
            return
        }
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
        if(gate.state.stage!=AuthStage.READY) { listedDestinations=emptySet();sendWatch?.done?.cancel() }
        if (stage == AuthStage.CLOSED) {
            closeWatch?.let { main.removeCallbacks(it) }; closeWatch = null
            closureKind = if (logoutObserved) "LOGOUT_STATE_AND_CLOSED" else "CLOSED_ONLY"
            pendingConfig=null;restoringConfig=false
            client = null; epoch++; tasks.cancel(); if(owner === this) owner = null
        }
        if(gate.state.stage==AuthStage.PARAMETERS && restoreOnStart && !restoreAttempted) {
            restoreAttempted=true;restoringConfig=true
            val current=epoch
            emit()
            tasks.launch {
                try {
                    val restored=restoreParametersInternal()
                    if(epoch==current) configurationStatus=if(restored) "RESTORE_REQUESTED" else "NO_SAVED_CONFIG"
                } catch(e:CancellationException){throw e}
                catch(_:Exception){if(epoch==current)configurationStatus="RESTORE_FAILED"}
                finally {if(epoch==current){restoringConfig=false;emit()}}
            }
        }
        watchClosing()
        emit()
        if (gate.state.stage == AuthStage.VERIFY_IDENTITY) request(AuthAction.IDENTITY, TdApi.GetMe())
    }
    suspend fun parameters(apiId: Int, apiHash: String, rememberConfig:Boolean=false):Boolean {
        checkThread(); require(apiId > 0 && apiHash.matches(Regex("[0-9a-fA-F]{32}")))
        if (gate.state.stage != AuthStage.PARAMETERS || gate.state.busy) return false
        val current = epoch
        var temporary: ByteArray? = null
        try {
            val key = withContext(Dispatchers.IO) {
                checkNotNull(catalog).requireSlot(slot)
                val k = vault.databaseKey()
                temporary = k
                check(vault.database.isDirectory || vault.database.mkdirs())
                check(vault.files.isDirectory || vault.files.mkdirs())
                k
            }
            if (current != epoch || gate.state.stage != AuthStage.PARAMETERS || gate.state.busy) return false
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
                applicationVersion = "11.2.1"
            }
            pendingConfig=if(rememberConfig) SavedApiConfig(apiId,apiHash) else null
            val started=request(AuthAction.PARAMETERS, p)
            if(!started)pendingConfig=null
            return started
        } finally { temporary?.fill(0) }
    }
    suspend fun restoreParameters():Boolean {
        check(!restoringConfig)
        return restoreParametersInternal()
    }
    private suspend fun restoreParametersInternal():Boolean {
        checkThread()
        check(gate.state.stage==AuthStage.PARAMETERS && !gate.state.busy)
        val current=epoch
        val choice=withContext(Dispatchers.IO) { checkNotNull(catalog).apiConfigForSlot(slot) } ?: return false
        if(current!=epoch || gate.state.stage!=AuthStage.PARAMETERS || gate.state.busy) return false
        // Inherited app credentials are saved to the new isolated slot only after GetMe.
        return parameters(choice.config.apiId,choice.config.apiHash,choice.inherited)
    }
    fun configurationStatus():String = configurationStatus
    fun phone(number: String) { checkThread(); require(number.matches(Regex("\\+[1-9][0-9]{6,14}"))); request(AuthAction.PHONE, TdApi.SetAuthenticationPhoneNumber(number, null)) }
    fun code(value: String) { checkThread(); require(value.length in 1..32); request(AuthAction.CODE, TdApi.CheckAuthenticationCode(value)) }
    fun password(value: String) { checkThread(); require(value.isNotEmpty() && value.length <= 256); request(AuthAction.PASSWORD, TdApi.CheckAuthenticationPassword(value)) }
    fun resend() {
        checkThread()
        if (!canResend || android.os.SystemClock.elapsedRealtime() < nextResendAt) return
        if (request(AuthAction.RESEND, TdApi.ResendAuthenticationCode(null))) canResend = false
    }
    /** Background resource release only; never logs out or cancels scheduled messages. */
    fun closeIfIdle():Boolean {
        checkThread()
        if(client==null || !OwnerIdlePolicy.mayClose(gate.state.stage,gate.state.busy,posting,readBusy,restoringConfig)) return false
        return request(AuthAction.CLOSE,TdApi.Close())
    }
    fun close() { checkThread(); check(!posting); pendingConfig=null; request(AuthAction.CLOSE, TdApi.Close()) }
    fun logout() { checkThread(); check(!posting); request(AuthAction.LOGOUT, TdApi.LogOut()) }
    /** User-triggered single-account snapshot, not a full synchronized chat index.
     * Only bounded read queries, no message history, sending, joining or member enumeration.
     */
    private fun interface ProviderRead {
        suspend fun call(function: TdApi.Function<*>):TdApi.Object
    }
    /** A single bounded read operation, scoped to the current authenticated identity and client. */
    private suspend fun <T> withReadyRead(block:suspend (ProviderRead,Long)->T):T {
        checkThread()
        check(REAL_AUTH_ACCEPTED && gate.state.stage==AuthStage.READY && !gate.state.busy && !readBusy)
        val account=checkNotNull(gate.state.accountId)
        val active=checkNotNull(client)
        val current=epoch
        fun valid() = epoch==current && client===active && gate.state.stage==AuthStage.READY &&
            gate.state.accountId==account && !gate.state.busy
        val reader=ProviderRead { function ->
            check(valid())
            val result=withTimeout(10_000L) {
                suspendCancellableCoroutine<TdApi.Object> { continuation ->
                    active.send(function) { value -> if(continuation.isActive) continuation.resume(value) }
                }
            }
            check(valid())
            if(result is TdApi.Error && result.code==429) error("RATE_LIMIT")
            result
        }
        readBusy=true
        try {
            val result=withTimeout(60_000L) { block(reader,account) }
            check(valid())
            return result
        } finally { readBusy=false }
    }
    suspend fun readMainGroups(): LiveChatSnapshot = withReadyRead { read,_ ->
        listedDestinations=emptySet()
        val loaded=read.call(TdApi.LoadChats(null,LiveChatRules.LIMIT))
        check(loaded is TdApi.Ok || (loaded is TdApi.Error && loaded.code==404))
        val list=read.call(TdApi.GetChats(null,LiveChatRules.LIMIT)) as? TdApi.Chats ?: error("CHAT_LIST")
        collectChats(read,list,false)
    }
    /** Explicit local search of already known chats, no public discovery, join or auto-selection. */
    suspend fun searchKnownChannels(query:String):LiveChatSnapshot = withReadyRead { read,_ ->
        require(LiveChatRules.validSearch(query))
        listedDestinations=emptySet()
        val list=read.call(TdApi.SearchChats(query.trim(),null,LiveChatRules.LIMIT)) as? TdApi.Chats ?: error("CHAT_LIST")
        collectChats(read,list,true)
    }
    private suspend fun collectChats(read:ProviderRead,list:TdApi.Chats,channelsOnly:Boolean):LiveChatSnapshot {
        val ids=LiveChatRules.boundedIds(list.chatIds)
        val rows=mutableListOf<LiveChatRow>()
        var incomplete=list.totalCount>ids.size || ids.size==LiveChatRules.LIMIT
        for(id in ids) {
            val result=read.call(TdApi.GetChat(id))
            if(result !is TdApi.Chat || result.id!=id) {
                incomplete=true
                continue
            }
            val kind=when(val type=result.type) {
                is TdApi.ChatTypeBasicGroup -> LiveChatKind.GROUP
                is TdApi.ChatTypeSupergroup -> if(type.isChannel) LiveChatKind.CHANNEL else LiveChatKind.GROUP
                else -> null
            }
            if(kind!=null && (!channelsOnly || kind==LiveChatKind.CHANNEL))
                rows.add(LiveChatRow(id,LiveChatRules.title(result.title),kind))
        }
        listedDestinations=rows.map { it.id }.toSet()
        return LiveChatSnapshot(rows.toList(),ids.size,incomplete)
    }
    private fun content(p:TdApi.ChatPermissions?) =
        if(p==null) ContentPermissions() else ContentPermissions(p.canSendBasicMessages,p.canSendPhotos,p.canSendVideos)

    /** Inspect exactly one user-selected chat from the current list. No sending or member enumeration. */
    suspend fun inspectDestination(chatId:Long):LiveDestinationPermission = withReadyRead { read,account ->
        check(chatId in listedDestinations)
        fun result(facts:DestinationFacts) = LiveDestinationPermission(chatId,account,DestinationPermissionRules.assess(facts),facts.kind==LiveChatKind.CHANNEL && facts.role==DestinationRole.OWNER && !facts.unsupported)
        fun unknown() = LiveDestinationPermission(chatId,account,DestinationAssessment(DestinationPermissionState.UNKNOWN))
        val chat=read.call(TdApi.GetChat(chatId)) as? TdApi.Chat ?: return@withReadyRead unknown()
        if(chat.id!=chatId) return@withReadyRead unknown()
        val kind:LiveChatKind
        val unsupported:Boolean
        when(val type=chat.type) {
            is TdApi.ChatTypeBasicGroup -> {
                val group=read.call(TdApi.GetBasicGroup(type.basicGroupId)) as? TdApi.BasicGroup ?: return@withReadyRead unknown()
                if(group.id!=type.basicGroupId) return@withReadyRead unknown()
                kind=LiveChatKind.GROUP
                unsupported=!group.isActive || group.upgradedToSupergroupId!=0L
            }
            is TdApi.ChatTypeSupergroup -> {
                val group=read.call(TdApi.GetSupergroup(type.supergroupId)) as? TdApi.Supergroup ?: return@withReadyRead unknown()
                if(group.id!=type.supergroupId || group.isChannel!=type.isChannel) return@withReadyRead unknown()
                kind=if(type.isChannel) LiveChatKind.CHANNEL else LiveChatKind.GROUP
                // Topics, paid messages, direct-message groups, broadcast groups and restrictions
                // need dedicated handling; do not mark them eligible in this owner pilot.
                unsupported=group.isForum || group.isDirectMessagesGroup || group.isBroadcastGroup ||
                    group.paidMessageStarCount!=0L || group.restrictionInfo!=null
            }
            else -> return@withReadyRead unknown()
        }
        if(unsupported) return@withReadyRead result(DestinationFacts(kind,DestinationRole.UNKNOWN,unsupported=true))
        val member=read.call(TdApi.GetChatMember(chatId,TdApi.MessageSenderUser(account))) as? TdApi.ChatMember ?: return@withReadyRead unknown()
        val sender=member.memberId as? TdApi.MessageSenderUser ?: return@withReadyRead unknown()
        if(sender.userId!=account) return@withReadyRead unknown()
        val status=member.status
        val role=when(status) {
            is TdApi.ChatMemberStatusCreator -> if(status.isMember) DestinationRole.OWNER else DestinationRole.NON_MEMBER
            is TdApi.ChatMemberStatusAdministrator -> DestinationRole.ADMIN
            is TdApi.ChatMemberStatusMember -> if(status.memberUntilDate==0) DestinationRole.MEMBER else DestinationRole.UNKNOWN
            is TdApi.ChatMemberStatusRestricted -> if(status.isMember) DestinationRole.RESTRICTED_MEMBER else DestinationRole.NON_MEMBER
            is TdApi.ChatMemberStatusLeft,is TdApi.ChatMemberStatusBanned -> DestinationRole.NON_MEMBER
            else -> DestinationRole.UNKNOWN
        }
        result(DestinationFacts(kind,role,
            channelPost=(status as? TdApi.ChatMemberStatusAdministrator)?.rights?.canPostMessages==true,
            general=content(chat.permissions),
            personal=content((status as? TdApi.ChatMemberStatusRestricted)?.permissions)))
    }
    suspend fun lastPost():OwnerPostRecord? {
        checkThread()
        val account=checkNotNull(gate.state.accountId)
        check(gate.state.stage==AuthStage.READY)
        return withContext(Dispatchers.IO){journal.last(account)}
    }
    /** Only a user-reviewed marker from a previous connection may be acknowledged.
     * No provider call, automatic resend, or claim of successful/failed delivery. */
    suspend fun reviewUncertain(expected:OwnerPostRecord,confirmed:Boolean):OwnerPostRecord {
        checkThread()
        val account=checkNotNull(gate.state.accountId)
        check(gate.state.stage==AuthStage.READY && !gate.state.busy && !posting && !readBusy && sendWatch==null)
        // A new client must have been explicitly opened after the original attempt.
        check(!attemptStartedThisConnection)
        check(expected.accountId==account && confirmed)
        posting=true
        try {
            return withContext(Dispatchers.IO){journal.acknowledgeUncertain(expected,account,confirmed)}
        } finally {posting=false}
    }
    suspend fun postHistory():List<OwnerPostRecord> {
        checkThread()
        val account=checkNotNull(gate.state.accountId)
        check(gate.state.stage==AuthStage.READY && !posting)
        val current=epoch
        val result=withContext(Dispatchers.IO){journal.history(account)}
        check(current==epoch && gate.state.stage==AuthStage.READY && gate.state.accountId==account)
        return result
    }
    /** Read only the selected owned channel's actual scheduled-message snapshot. */
    suspend fun scheduledPosts(chatId:Long):OwnerScheduledSnapshot {
        check(!posting)
        val permission=inspectDestination(chatId)
        check(permission.ownedChannel)
        return withReadyRead { read,account ->
            check(account==permission.accountId && chatId in listedDestinations)
            val result=read.call(TdApi.GetChatScheduledMessages(chatId)) as? TdApi.Messages ?: error("SCHEDULE_LIST")
            val rows=result.messages.asSequence().filter{it.chatId==chatId && it.isOutgoing && it.id!=0L && it.sendingState==null}
                .mapNotNull { message ->
                    val state=message.schedulingState as? TdApi.MessageSchedulingStateSendAtDate ?: return@mapNotNull null
                    if(state.sendDate<=0 || state.repeatPeriod<0) null
                    else OwnerScheduledRow(message.id,state.sendDate,state.repeatPeriod)
                }.distinctBy{it.messageId}.take(50).toList()
            OwnerScheduledSnapshot(account,chatId,rows,result.totalCount>rows.size || result.messages.size>rows.size)
        }
    }
    /** Explicit one-message mutation, only for a locally recorded schedule in an owned channel.
     * Never automatically repeat a mutation if the result is uncertain. */
    suspend fun controlSchedule(chatId:Long,expected:OwnerScheduledRow,newAt:Int?):ScheduleControlOutcome {
        checkThread()
        check(!posting && !readBusy)
        posting=true
        try {
            val permission=inspectDestination(chatId)
            check(permission.ownedChannel)
            val account=permission.accountId
            val history=withContext(Dispatchers.IO){journal.history(account)}
            fun now()=System.currentTimeMillis()/1000L
            check(OwnerScheduleControl.eligible(account,chatId,expected,history,now()))
            check(newAt==null || OwnerScheduleControl.validNewTime(expected,newAt,now()))
            return withReadyRead { read,currentAccount ->
                check(currentAccount==account && chatId in listedDestinations)
                val initial=read.call(TdApi.GetChatScheduledMessages(chatId)) as? TdApi.Messages ?: error("SCHEDULE_LIST")
                val message=initial.messages.singleOrNull{it.chatId==chatId && it.id==expected.messageId}
                    ?: error("SCHEDULE_CHANGED")
                val state=message.schedulingState as? TdApi.MessageSchedulingStateSendAtDate ?: error("SCHEDULE_CHANGED")
                check(message.isOutgoing && message.sendingState==null && message.mediaAlbumId==0L &&
                    message.forwardInfo==null && message.paidMessageStarCount==0L)
                check(OwnerScheduleControl.same(expected,OwnerScheduledRow(message.id,state.sendDate,state.repeatPeriod)))
                val properties=read.call(TdApi.GetMessageProperties(chatId,message.id)) as? TdApi.MessageProperties ?: error("SCHEDULE_PROPERTIES")
                check(OwnerScheduleControl.eligible(account,chatId,expected,history,now()))
                check(newAt==null || OwnerScheduleControl.validNewTime(expected,newAt,now()))
                // Final exact-ID check immediately before mutation, not a local cached history claim.
                val fresh=read.call(TdApi.GetMessage(chatId,message.id)) as? TdApi.Message ?: error("SCHEDULE_CHANGED")
                val freshState=fresh.schedulingState as? TdApi.MessageSchedulingStateSendAtDate ?: error("SCHEDULE_CHANGED")
                check(fresh.chatId==chatId && fresh.id==message.id && fresh.isOutgoing && fresh.sendingState==null &&
                    fresh.mediaAlbumId==0L && fresh.forwardInfo==null && fresh.paidMessageStarCount==0L &&
                    OwnerScheduleControl.same(expected,OwnerScheduledRow(fresh.id,freshState.sendDate,freshState.repeatPeriod)))
                check(OwnerScheduleControl.eligible(account,chatId,expected,history,now()))
                check(newAt==null || OwnerScheduleControl.validNewTime(expected,newAt,now()))
                val command=if(newAt==null) {
                    check(properties.canBeDeletedForAllUsers)
                    TdApi.DeleteMessages(chatId,longArrayOf(message.id),true)
                } else {
                    check(properties.canEditSchedulingState)
                    TdApi.EditMessageSchedulingState(chatId,message.id,TdApi.MessageSchedulingStateSendAtDate(newAt,0))
                }
                val ack=read.call(command)
                if(ack !is TdApi.Ok) return@withReadyRead ScheduleControlOutcome.UNCONFIRMED
                val after=read.call(TdApi.GetChatScheduledMessages(chatId)) as? TdApi.Messages
                    ?: return@withReadyRead ScheduleControlOutcome.UNCONFIRMED
                val updated=after.messages.filter{it.chatId==chatId && it.id==message.id}
                if(newAt==null) {
                    if(updated.isEmpty() && after.totalCount==after.messages.size) ScheduleControlOutcome.CANCEL_ACKNOWLEDGED
                    else ScheduleControlOutcome.UNCONFIRMED
                } else {
                    val item=updated.singleOrNull()
                    val next=item?.schedulingState as? TdApi.MessageSchedulingStateSendAtDate
                    if(item?.isOutgoing==true && item.sendingState==null && next?.sendDate==newAt && next.repeatPeriod==0)
                        ScheduleControlOutcome.UPDATED else ScheduleControlOutcome.UNCONFIRMED
                }
            }
        } finally {posting=false}
    }
    /** Owner-only acceptance action, one explicit text post to a channel owned by this account.
     * No batch, background, retry, group sends, paid messages or scheduling.
     */
    private fun matchesSchedule(message:TdApi.Message,at:Int):Boolean {
        val state=message.schedulingState
        return if(at==0) state==null else state is TdApi.MessageSchedulingStateSendAtDate && state.sendDate==at && state.repeatPeriod==0
    }
    suspend fun postOwnedChannel(chatId:Long,text:String,scheduledAt:Int=0,media:OwnerMediaInput?=null):OwnerPostRecord {
        checkThread()
        require(if(media==null)OwnerPostRules.validText(text) else text.length<=1024 && !text.contains('\u0000'))
        require(scheduledAt==0 || OwnerPostRules.validSchedule(scheduledAt.toLong(),System.currentTimeMillis()/1000L))
        check(!posting && !readBusy && REAL_AUTH_ACCEPTED)
        posting=true
        try {
            val permission=inspectDestination(chatId)
            check(permission.ownedChannel && when(media?.kind){null->permission.assessment.content.text;OwnerMediaKind.PHOTO->permission.assessment.content.photo;OwnerMediaKind.VIDEO->permission.assessment.content.video})
            val account=permission.accountId
            val active=checkNotNull(client)
            val current=epoch
            fun valid()=epoch==current && client===active && gate.state.stage==AuthStage.READY &&
                gate.state.accountId==account && !gate.state.busy
            check(valid())
            attemptStartedThisConnection=true
            val record=withContext(NonCancellable+Dispatchers.IO){journal.begin(account,chatId,scheduledAt)}
            // No retry after dispatch starts; local validation errors before dispatch are distinct.
            val watch=SendWatch(chatId,scheduledAt)
            var dispatchStarted=false
            sendWatch=watch
            try {
                check(valid())
                val staged=if(media==null)null else withContext(Dispatchers.IO){OwnerMediaStage.prepare(context,slot,record.attempt,media,text)}
                check(valid())
                check(scheduledAt==0 || OwnerPostRules.validSchedule(scheduledAt.toLong(),System.currentTimeMillis()/1000L))
                val input=staged?.second ?: TdApi.InputMessageText(TdApi.FormattedText(text,emptyArray<TdApi.TextEntity>()),
                    TdApi.LinkPreviewOptions(true,"",false,false,false),false)
                val options=TdApi.MessageSendOptions().apply {
                    disableNotification=true
                    allowPaidBroadcast=false
                    paidMessageStarCount=0
                    onlyPreview=false
                    if(scheduledAt>0)schedulingState=TdApi.MessageSchedulingStateSendAtDate(scheduledAt,0)
                }
                val response=withTimeout(30_000L) {
                    suspendCancellableCoroutine<TdApi.Object>{ c ->
                        dispatchStarted=true
                        active.send(TdApi.SendMessage(chatId,null,null,options,null,input)){ value ->
                            if(c.isActive)c.resume(value)
                        }
                    }
                }
                check(valid())
                // An immediate Error or malformed response cannot establish delivery; retain marker.
                val message=response as? TdApi.Message ?: return record
                check(message.chatId==chatId && message.isOutgoing && message.id!=0L && matchesSchedule(message,scheduledAt))
                val receipt=when(message.sendingState) {
                    null -> SendReceipt(message.id,if(scheduledAt>0)OwnerPostState.SCHEDULED else OwnerPostState.SENT,message.id)
                    is TdApi.MessageSendingStateFailed -> SendReceipt(message.id,OwnerPostState.FAILED,0)
                    is TdApi.MessageSendingStatePending -> {
                        watch.match(message.id)
                        withTimeout(if(media==null)45_000L else 180_000L){watch.done.await()}
                    }
                    else -> return record
                }
                check(valid())
                return withContext(Dispatchers.IO){
                    journal.finish(record,receipt.state,receipt.finalId).also { staged?.first?.delete() }
                }
            } catch(e:Exception) {
                if(!dispatchStarted) withContext(NonCancellable+Dispatchers.IO){
                    journal.finish(record,OwnerPostState.NOT_DISPATCHED,0)
                    OwnerMediaStage.cleanupUnsent(context,slot,record.attempt)
                }
                throw e
            } finally {sendWatch=null}
        } finally {posting=false}
    }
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
        val timeout = Runnable { if (epoch == current && gate.isPending(ticket)) { pendingConfig=null; gate.timeout(ticket); emit() } }
        main.postDelayed(timeout, 45_000L)
        try {
            active.send(function) { value -> main.post {
                if (epoch != current || !gate.isPending(ticket)) { main.removeCallbacks(timeout); return@post }
                if (action == AuthAction.IDENTITY && value is TdApi.User) {
                    val id = value.id
                    val config=pendingConfig
                    pendingConfig=null
                    tasks.launch {
                        try {
                            val bound = withContext(Dispatchers.IO) {
                                checkNotNull(catalog).verifyAndBind(slot,id)
                            }
                            if (epoch == current && gate.isPending(ticket)) {
                                if(id>0 && (bound==null || bound==id) && config!=null) {
                                    configurationStatus=try {
                                        withContext(Dispatchers.IO) { vault.saveApiConfig(config,id) }
                                        "SAVED"
                                    } catch(e:CancellationException) { throw e }
                                    catch(_:Exception) { "SAVE_FAILED" }
                                }
                                if(epoch==current && gate.isPending(ticket))
                                    gate.complete(ticket, identity = id, boundIdentity = bound)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: DuplicatePilotIdentity) {
                            if (epoch == current) gate.complete(ticket,error="DUPLICATE_IDENTITY")
                        }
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
                    if(action==AuthAction.PARAMETERS) pendingConfig=null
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
