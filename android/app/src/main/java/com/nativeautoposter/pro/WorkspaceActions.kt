package com.nativeautoposter.pro

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

private fun JSONObject?.rows():List<JSONObject> {
    val a=this?.optJSONArray("items")?:return emptyList()
    return (0 until a.length()).mapNotNull{a.optJSONObject(it)}
}
private fun obj(vararg pairs:Pair<String,Any>):JSONObject=JSONObject().apply{pairs.forEach{put(it.first,it.second)}}
@Composable
fun WorkspaceActions(page:String,api:Api,data:JSONObject?,working:Boolean,tr:(String,String)->String,run:(suspend ()->Unit)->Unit,reload:suspend ()->Unit){
    var name by remember(page){mutableStateOf("")}
    var readiness by remember(page){mutableStateOf<JSONObject?>(null)}
    var detail by remember(page){mutableStateOf<JSONObject?>(null)}
    var revokedRows by remember(page){mutableStateOf(listOf<JSONObject>())}
    var revokedCursor by remember(page){mutableStateOf("")}
    var revokedShown by remember(page){mutableStateOf(false)}
    var confirm by remember(page){mutableStateOf<Pair<String,suspend ()->Unit>?>(null)}
    var selectedPost by remember(page){mutableStateOf("")}
    var account by remember(page){mutableStateOf("")}
    var groupIds by remember(page){mutableStateOf(setOf<String>())}
    var postRows by remember(page){mutableStateOf(listOf<JSONObject>())}
    var accountRows by remember(page){mutableStateOf(listOf<JSONObject>())}
    var groupRows by remember(page){mutableStateOf(listOf<JSONObject>())}
    var whenText by remember(page){mutableStateOf("")}
    var kind by remember(page){mutableStateOf("once")}
    var mediaRows by remember(page){mutableStateOf(listOf<JSONObject>())}
    var selectedMedia by remember(page){mutableStateOf(listOf<String>())}
    var caption by remember(page){mutableStateOf("")}
    var jobLookup by remember(page){mutableStateOf("")}
    var editId by remember(page){mutableStateOf("")}
    var editVersion by remember(page){mutableStateOf(0)}
    var editText by remember(page){mutableStateOf("")}
    var targetCursor by remember(page){mutableStateOf<String?>(null)}
    var accountCursor by remember(page){mutableStateOf<String?>(null)}
    val context=LocalContext.current
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri:Uri? ->
        if(uri!=null)run{
            val pair=withContext(Dispatchers.IO){
                val mime=context.contentResolver.getType(uri)?:error("Unknown media type")
                require(mime in listOf("image/jpeg","image/png","image/webp","video/mp4"))
                val bytes=context.contentResolver.openInputStream(uri)?.use{input->
                    val out=java.io.ByteArrayOutputStream();val b=ByteArray(8192)
                    while(true){val n=input.read(b);if(n<0)break;require(out.size()+n<=8*1024*1024);out.write(b,0,n)};out.toByteArray()
                }?:error("Cannot open file")
                bytes to mime
            }
            api.upload(pair.first,pair.second);reload()
        }
    }
    when(page){
        "Health"->{
            OutlinedButton(enabled=!working,onClick={run{readiness=api.call("/system/readiness")}}){Text(tr("কনফিগারেশন যাচাই","Check configuration"))}
            readiness?.let{r->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(tr("মোড: ","Mode: ")+r.optString("mode"))
                Text(if(r.optBoolean("configuration_checks_passed"))tr("কনফিগারেশন পরীক্ষায় সমস্যা ধরা পড়েনি","No configuration issue reported") else tr("কনফিগারেশন পর্যালোচনা প্রয়োজন","Configuration requires review"))
                val issues=r.optJSONArray("issues")
                if(issues!=null)for(i in 0 until issues.length()){
                    val code=issues.optString(i);Text(when(code){
                        "COMMERCIAL_DELIVERY_DISABLED"->tr("বাণিজ্যিক ডেলিভারি বন্ধ","Commercial delivery disabled")
                        "DEPLOYMENT_PAUSED"->tr("ডিপ্লয়মেন্ট স্থগিত","Deployment paused")
                        "DELIVERY_CONFIG_DISABLED"->tr("ডেলিভারি কনফিগার করা হয়নি","Delivery not configured")
                        "SIMULATION_ONLY"->tr("শুধু সিমুলেশন","Simulation only")
                        "WORKER_OFFLINE"->tr("Worker অফলাইন","Worker offline")
                        "ACCOUNT_NOT_REGISTERED"->tr("অ্যাকাউন্ট নিবন্ধিত নয়","Account not registered")
                        "ACCOUNT_REVOKED"->tr("অ্যাকাউন্ট প্রত্যাহার করা হয়েছে","Account revoked")
                        "TARGET_STATUS_STALE"->tr("চ্যানেলের যাচাই পুরোনো","Channel verification stale")
                        "TARGET_PERMISSION_UNCONFIRMED"->tr("চ্যানেলের অনুমতি নিশ্চিত নয়","Channel permission unconfirmed")
                        "TARGET_OPT_IN_REQUIRED"->tr("চ্যানেল পুনরায় নির্বাচন করুন","Channel opt-in required")
                        "PROVIDER_COOLDOWN"->tr("প্রোভাইডারের অপেক্ষার সময় চলছে","Provider cooldown active")
                        else->code
                    },color=MaterialTheme.colorScheme.error)
                }
                Text(tr("এটি লাইভ Telegram বা Production-এর স্বীকৃতি নয়।","This does not verify live Telegram or production readiness."))
            }}}
        }
        "Payments"->{
            var channel by remember{mutableStateOf("")};var reference by remember{mutableStateOf("")};var amount by remember{mutableStateOf("")}
            Text(tr("শুধু পরীক্ষামূলক রেকর্ড। এখন বাস্তবে টাকা পাঠাবেন না।","Development records only. Do not send real money."),color=MaterialTheme.colorScheme.error)
            OutlinedTextField(channel,{channel=it.take(40)},label={Text(tr("পেমেন্ট মাধ্যম","Payment channel"))},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(reference,{reference=it.take(100)},label={Text(tr("রেফারেন্স","Reference"))},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(amount,{amount=it.filter{c->c in '0'..'9'}.take(9)},label={Text(tr("পরিমাণ (পয়সা)","Amount (minor units)"))},modifier=Modifier.fillMaxWidth())
            val minor=amount.toLongOrNull()?:0L
            Button(enabled=!working&&channel.isNotBlank()&&reference.isNotBlank()&&minor in 1L..100000000L,onClick={run{api.call("/payments","POST",obj("channel" to channel,"reference" to reference,"amount_minor" to minor));channel="";reference="";amount="";reload()}}){Text(tr("রেকর্ড জমা দিন","Submit record"))}
        }
        "Accounts"->{
            Text(tr("ডেমো পরীক্ষার জন্য নাম দিন, অ্যাকাউন্ট তৈরি করুন, তারপর ডেমো সিঙ্ক চাপুন।","For a simulation, enter a name, create a demo account, then tap Demo sync."),style=MaterialTheme.typography.bodyMedium)
            if((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0){
                var authExpanded by remember(page){mutableStateOf(false)}
                Button(enabled=!working&&!authExpanded,onClick={authExpanded=true},modifier=Modifier.fillMaxWidth()){Text(tr("Telegram অ্যাকাউন্ট যুক্ত করুন (পরীক্ষামূলক)","Connect Telegram account (experimental)"))}
                if(authExpanded)OwnerPersonalAuth(working,tr,run,onClose={authExpanded=false})
            }
            Text(tr("নিজস্ব একটি চ্যানেলে ব্যক্তিগত পোস্টিং পাইলট ঐচ্ছিক; লাইভ যাচাই বাকি।","Optional single owned-channel personal posting pilot; live validation pending."))
            OutlinedButton(enabled=!working,onClick={run{readiness=api.call("/accounts/connection-readiness")}}){Text(tr("সংযোগের অবস্থা যাচাই","Check connection readiness"))}
            readiness?.let{r->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Text(if(r.optBoolean("owner_personal_delivery_enabled"))tr("নিজস্ব চ্যানেলের পোস্টিং পাইলট কনফিগার করা হয়েছে; লাইভ যাচাই বাকি","Owned-channel posting pilot configured; live verification pending") else tr("ব্যক্তিগত পোস্টিং বন্ধ","Personal posting disabled"))
                val ph=r.optJSONObject("personal_session_health")
                val label=when(ph?.optString("state")){
                    "verified"->tr("Worker সেশন পরিচয় যাচাই করেছে (পরীক্ষামূলক)","Worker reports session identity verified (experimental)")
                    "missing"->tr("সেশন নেই","No saved session")
                    "unauthorized"->tr("সেশন অনুমোদিত নয়","Session unauthorized")
                    "identity_mismatch"->tr("অ্যাকাউন্ট পরিচয় মিলছে না","Account identity mismatch")
                    "quarantined"->tr("সেশন স্থগিত","Session quarantined")
                    "disabled"->tr("সেশন পর্যবেক্ষণ বন্ধ","Session monitoring disabled")
                    else->tr("সেশন অবস্থা অনুপলব্ধ","Session status unavailable")
                }
                Text(label)
                if(ph?.optString("target_state")=="owned")Text(tr("নির্ধারিত চ্যানেলের মালিকানা যাচাই রিপোর্ট","Configured channel ownership reported"))
                Text(if(r.optBoolean("owner_personal_media_enabled"))tr("ব্যক্তিগত মিডিয়া চালু (লাইভ যাচাই বাকি)","Personal media enabled (live validation pending)") else tr("ব্যক্তিগত মিডিয়া বন্ধ","Personal media disabled"))
                Text(if(r.optBoolean("bot_media_enabled"))tr("চ্যানেল মিডিয়া সক্রিয় (লাইভ যাচাই বাকি)","Channel media enabled (live verification pending)") else tr("চ্যানেল মিডিয়া বন্ধ","Channel media disabled"))
                Text(if(r.optBoolean("bot_pilot_enabled"))tr("Bot API pilot কনফিগার করা হয়েছে; অনুমতি যাচাই করুন","Bot API pilot configured; verify permissions") else tr("Bot API pilot বন্ধ","Bot API pilot disabled"))
                Text(if(r.optBoolean("worker_online"))tr("Worker অনলাইন","Worker online") else tr("Worker অফলাইন","Worker offline"))
                Text(tr("নিরাপদ অনুমোদন ব্যবস্থা যাচাই বাকি। কোনো OTP/2FA এখানে দেবেন না।","Secure authorization transport is not validated. Do not enter OTP/2FA here."))
            }}}
            detail?.let{d->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                Text(d.optString("display_name",d.optString("id")),style=MaterialTheme.typography.titleMedium)
                val g=d.optJSONObject("groups");Text(tr("গ্রুপ: ","Groups: ")+(g?.optInt("total")?:0));Text(tr("সক্রিয়: ","Enabled: ")+(g?.optInt("enabled")?:0))
                Text(if(d.optBoolean("local_revoked"))tr("স্থানীয় সংযোগ বাতিল; Telegram Devices আলাদাভাবে যাচাই করুন।","Locally revoked; verify Telegram Devices separately.") else tr("স্থানীয় সংযোগ সক্রিয়","Local connection active"))
                val counts=d.optJSONArray("jobs");if(counts!=null)for(i in 0 until counts.length()){val j=counts.optJSONObject(i)?:continue;Text(j.optString("state")+": "+j.optInt("total"))}
                val history=d.optJSONArray("sync_history");if(history!=null)for(i in 0 until history.length()){val h=history.optJSONObject(i)?:continue;Text(java.time.Instant.ofEpochSecond(h.optLong("synced_at")).atZone(ZoneId.of("Asia/Dhaka")).toLocalDateTime().toString()+" • "+h.optInt("target_count")+" "+tr("গন্তব্য","targets")+" • "+h.optString("source"))}
                TextButton(onClick={detail=null}){Text(tr("বন্ধ করুন","Close"))}
            }}}
            OutlinedButton(enabled=!working,onClick={run{val r=api.call("/accounts?scope=revoked&limit=20");revokedRows=r.rows();revokedCursor=r.optString("next_cursor","").let{if(it=="null") "" else it};revokedShown=true}}){Text(tr("বিচ্ছিন্ন অ্যাকাউন্টের ইতিহাস","Disconnected account history"))}
            if(revokedShown){
                if(revokedRows.isEmpty())Text(tr("কোনো বিচ্ছিন্ন অ্যাকাউন্ট নেই","No disconnected accounts"))
                revokedRows.forEach{a->OutlinedButton(enabled=!working,onClick={run{detail=api.call("/accounts/"+a.optString("id")+"/detail")}}){Text(a.optString("display_name",a.optString("id")))}}
                if(revokedCursor.isNotBlank())OutlinedButton(enabled=!working,onClick={run{val r=api.call("/accounts?scope=revoked&limit=20&cursor="+revokedCursor);revokedRows=revokedRows+r.rows();revokedCursor=r.optString("next_cursor","").let{if(it=="null") "" else it}}}){Text(tr("আরও দেখুন","Load more"))}
                TextButton(onClick={revokedShown=false;revokedRows=emptyList();revokedCursor=""}){Text(tr("ইতিহাস বন্ধ করুন","Close history"))}
            }
            OutlinedTextField(name,{name=it.take(80)},label={Text(tr("ডেমো নাম","Demo name"))},modifier=Modifier.fillMaxWidth())
            Button(enabled=!working&&name.isNotBlank(),onClick={run{api.call("/accounts/demo","POST",obj("name" to name));name="";reload()}}){Text(tr("ডেমো অ্যাকাউন্ট তৈরি","Create demo account"))}
            data.rows().forEach{a->
                val id=a.optString("id");val title=a.optString("display_name",id)
                Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(title); Text(a.optString("status"))
                    OutlinedButton(enabled=!working,onClick={run{detail=api.call("/accounts/$id/detail")}}){Text(tr("বিস্তারিত ও সিঙ্ক ইতিহাস","Details & sync history"))}
                    if(a.optString("status")=="mock"){
                        listOf("initial" to tr("ডেমো সিঙ্ক","Demo sync"),"renamed" to tr("নাম পরিবর্তন পরীক্ষা","Test rename"),"removed" to tr("গ্রুপ অপসারণ পরীক্ষা","Test removal"),"restricted" to tr("অনুমতি বাতিল পরীক্ষা","Test permission loss")).forEach{(scenario,label)->
                            OutlinedButton(enabled=!working,onClick={run{api.call("/accounts/$id/demo-sync","POST",obj("scenario" to scenario));reload()}}){Text(label)}
                        }
                    }
                    TextButton(enabled=!working,onClick={confirm=tr("স্থানীয় অ্যাকাউন্ট, গ্রুপ ও জব বন্ধ করবেন? এটি Telegram-এর সেশন বাতিল করে না।","Revoke local account and stop its jobs? This does not revoke a Telegram session.") to {api.call("/accounts/$id","DELETE");detail=null;reload()}}){Text(tr("বিচ্ছিন্ন করুন","Disconnect"))}
                }}
            }
        }
        "Groups"->data.rows().forEach{g->
            val enabled=g.optInt("enabled")==1;val id=g.optString("id")
            Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                Text(g.optString("title"));Text("ID: ${g.optString("peer_id")}");Text(g.optString("permission"))
                Row{Checkbox(checked=enabled,enabled=!working&&g.optString("permission")=="allowed",onCheckedChange={value->run{api.call("/groups/$id","POST",obj("enabled" to value));reload()}});Text(tr("পোস্টের জন্য নির্বাচন","Opt in for posting"))}
            }}
        }
        "Templates"->{
            OutlinedButton(enabled=!working,onClick={run{postRows=api.call("/posts").rows();selectedPost=""}}){Text(tr("ড্রাফট লোড করুন","Load drafts"))}
            postRows.forEach{post->Row{RadioButton(selected=selectedPost==post.optString("id"),onClick={selectedPost=post.optString("id")},enabled=!working);Text(post.optString("body").take(80).ifBlank{tr("মিডিয়া ড্রাফট","Media draft")})}}
            OutlinedTextField(name,{name=it.take(100)},label={Text(tr("টেমপ্লেটের নাম","Template name"))},modifier=Modifier.fillMaxWidth())
            Button(enabled=!working&&selectedPost.isNotBlank()&&name.isNotBlank(),onClick={run{api.call("/templates","POST",obj("name" to name,"post_id" to selectedPost));name="";selectedPost="";reload()}}){Text(tr("টেমপ্লেট তৈরি","Create template"))}
            data.rows().forEach{t->
                val id=t.optString("id");val v=t.optInt("version")
                Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(t.optString("name"));Text(t.optString("body").take(160))
                    OutlinedButton(enabled=!working&&v>0,onClick={editId=id;editVersion=v;editText=t.optString("name")}){Text(tr("নাম পরিবর্তন","Rename"))}
                    TextButton(enabled=!working&&v>0,onClick={confirm=tr("শুধু টেমপ্লেট মুছবেন? মূল ড্রাফট থাকবে।","Delete this template? The original draft remains.") to {api.call("/templates/$id","DELETE",ifMatch=v);editId="";reload()}}){Text(tr("মুছুন","Delete"))}
                }}
            }
            if(editId.isNotBlank()){
                OutlinedTextField(editText,{editText=it.take(100)},label={Text(tr("নতুন নাম","New name"))},modifier=Modifier.fillMaxWidth())
                Button(enabled=!working&&editText.isNotBlank(),onClick={run{api.call("/templates/$editId","POST",obj("name" to editText,"version" to editVersion));editId="";editText="";reload()}}){Text(tr("সংরক্ষণ","Save"))}
                TextButton(enabled=!working,onClick={editId="";editText=""}){Text(tr("বাতিল","Cancel"))}
            }
        }
        "Media"->{
            Text(tr("প্রতি ফাইল সর্বোচ্চ ৮ MiB।","Maximum 8 MiB per file."))
            Button(enabled=!working,onClick={picker.launch(arrayOf("image/jpeg","image/png","image/webp","video/mp4"))}){Text(tr("ছবি বা ভিডিও আপলোড","Upload photo or video"))}
            data.rows().forEach{m->Text("${m.optString("mime")} • ${m.optString("state")} • ${m.optLong("size_bytes")} bytes")}
        }
        "Posts","Schedule"->{
            OutlinedButton(enabled=!working,onClick={run{postRows=api.call("/posts").rows();val ar=api.call("/accounts?limit=30");accountRows=ar.rows();accountCursor=ClientRules.cursor(ar.optString("next_cursor"));groupRows=emptyList();targetCursor=null;groupIds=emptySet();account="";selectedPost=""}}){Text(tr("পোস্টিং সেটআপ লোড","Load posting setup"))}
            postRows.forEach{p->Row{RadioButton(selected=selectedPost==p.optString("id"),onClick={selectedPost=p.optString("id")},enabled=!working);Text(p.optString("body").take(80).ifBlank{tr("মিডিয়া পোস্ট","Media post")})}}
            accountRows.forEach{a->Row{RadioButton(selected=account==a.optString("id"),enabled=!working,onClick={run{account=a.optString("id");groupIds=emptySet();groupRows=emptyList();targetCursor=null;val gr=api.call("/groups?account_id=$account&limit=30");groupRows=gr.rows();targetCursor=ClientRules.cursor(gr.optString("next_cursor"))}});Text(a.optString("display_name",a.optString("id")))}}
            accountCursor?.let{cursor->OutlinedButton(enabled=!working,onClick={run{val ar=api.call("/accounts?limit=30&cursor=$cursor");accountRows=(accountRows+ar.rows()).distinctBy{it.optString("id")};accountCursor=ClientRules.cursor(ar.optString("next_cursor"))}}){Text(tr("আরও অ্যাকাউন্ট","More accounts"))}}
            groupRows.filter{it.optInt("enabled")==1&&it.optString("permission")=="allowed"}.forEach{g->val id=g.optString("id");Row{Checkbox(checked=id in groupIds,enabled=!working&&(id in groupIds||groupIds.size<10),onCheckedChange={groupIds=if(it)groupIds+id else groupIds-id});Text(g.optString("title"))}}
            targetCursor?.let{cursor->OutlinedButton(enabled=!working,onClick={run{val gr=api.call("/groups?account_id=$account&limit=30&cursor=$cursor");groupRows=(groupRows+gr.rows()).distinctBy{it.optString("id")};targetCursor=ClientRules.cursor(gr.optString("next_cursor"))}}){Text(tr("আরও গন্তব্য","More destinations"))}}
            if(page=="Schedule"){
                OutlinedTextField(whenText,{whenText=it},label={Text("Dhaka: yyyy-MM-dd HH:mm")},modifier=Modifier.fillMaxWidth())
                listOf("once","daily","weekly").forEach{k->Row{RadioButton(selected=kind==k,onClick={kind=k});Text(k)}}
            }
            Button(enabled=!working&&selectedPost.isNotBlank()&&account.isNotBlank()&&groupIds.isNotEmpty()&&(page!="Schedule"||whenText.isNotBlank()),onClick={
                confirm=tr("Bot API বা ব্যক্তিগত pilot অ্যাকাউন্ট বেছে নিলে অনুমোদিত চ্যানেলে বাস্তব পোস্ট যেতে পারে। মিডিয়ার জন্য আলাদা opt-in প্রয়োজন। ডেমো অ্যাকাউন্ট বাস্তব পোস্ট পাঠায় না।","A Bot API or owner personal pilot may send real posts to its authorized channel (media requires separate opt-in). Demo accounts never send messages.") to {
                    val b=obj("account_id" to account,"group_ids" to JSONArray(groupIds.toList()))
                    if(page=="Posts")api.call("/posts/$selectedPost/send","POST",b) else {
                        val due=try{ClientRules.due(whenText,java.time.Instant.now().epochSecond)}catch(_:Exception){throw SafeError("INVALID_SCHEDULE_TIME")}
                        api.call("/schedules","POST",b.put("post_id",selectedPost).put("kind",kind).put("next_due",due))
                    };reload()
                }
            }){Text(tr("জব তৈরি","Create job"))}
            if(page=="Posts"){
                data.rows().forEach{post->
                    val id=post.optString("id");val v=post.optInt("version")
                    OutlinedButton(enabled=!working&&v>0,onClick={editId=id;editVersion=v;editText=post.optString("body")}){Text(tr("ড্রাফট সম্পাদনা: ","Edit draft: ")+post.optString("body").take(32).ifBlank{id.take(8)})}
                }
                if(editId.isNotBlank()){
                    OutlinedTextField(editText,{editText=it.take(4096)},label={Text(tr("পোস্ট সম্পাদনা","Edit post"))},modifier=Modifier.fillMaxWidth())
                    Button(enabled=!working,onClick={run{api.call("/posts/$editId","POST",obj("body" to editText,"version" to editVersion));editId="";editText="";reload()}}){Text(tr("পরিবর্তন সংরক্ষণ","Save changes"))}
                    TextButton(enabled=!working,onClick={editId="";editText=""}){Text(tr("বাতিল","Cancel"))}
                }
                OutlinedButton(enabled=!working,onClick={run{mediaRows=api.call("/media").rows().filter{it.optString("state")=="ready"};selectedMedia=emptyList()}}){Text(tr("আপলোড করা মিডিয়া লোড","Load uploaded media"))}
                mediaRows.forEach{m->val id=m.optString("id");Row{Checkbox(checked=id in selectedMedia,enabled=!working&&(id in selectedMedia||selectedMedia.size<10),onCheckedChange={selectedMedia=if(it)selectedMedia+id else selectedMedia-id});Text("${m.optString("mime")} • ${id.take(8)}")}}
                if(mediaRows.isNotEmpty()){
                    OutlinedTextField(caption,{caption=it.take(1024)},label={Text(tr("ক্যাপশন","Caption"))},modifier=Modifier.fillMaxWidth())
                    Button(enabled=!working&&selectedMedia.isNotEmpty(),onClick={run{api.call("/posts","POST",obj("body" to caption,"media_ids" to JSONArray(selectedMedia)));selectedMedia=emptyList();caption="";reload()}}){Text(tr("মিডিয়া ড্রাফট সংরক্ষণ","Save media draft"))}
                }
            }else data.rows().forEach{s->
                val id=s.optString("id");val state=s.optString("state")
                Text("$state • ${s.optString("next_due")}")
                if(state!="cancelled")OutlinedButton(enabled=!working&&whenText.isNotBlank(),onClick={
                    confirm=tr("এই শিডিউলের সময় ও পুনরাবৃত্তি পরিবর্তন করবেন?","Change this schedule time and recurrence?") to {
                        val due=try{ClientRules.due(whenText,java.time.Instant.now().epochSecond)}catch(_:Exception){throw SafeError("INVALID_SCHEDULE_TIME")}
                        api.call("/schedules/$id/edit","POST",obj("version" to s.optInt("version"),"next_due" to due,"kind" to kind));reload()
                    }
                }){Text(tr("সময় ও নিয়ম পরিবর্তন","Edit time and recurrence"))}

                if(state!="cancelled")listOf(if(state=="active")"paused" else "active","cancelled").forEach{next->
                    OutlinedButton(enabled=!working,onClick={confirm=tr("শিডিউল পরিবর্তন করবেন?","Change schedule?") to {api.call("/schedules/$id","POST",obj("state" to next,"version" to s.optInt("version")));reload()}}){Text(next)}
                }
            }
        }
        "Activity"->{
            OutlinedTextField(jobLookup,{jobLookup=it.take(36)},label={Text(tr("জব ID দিয়ে খুঁজুন","Find by job ID"))},singleLine=true,modifier=Modifier.fillMaxWidth())
            Button(enabled=!working&&Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}").matches(jobLookup),onClick={run{detail=null;detail=api.call("/jobs/$jobLookup/detail")}}){Text(tr("রসিদ ও বিস্তারিত","Receipt and details"))}
            detail?.let{d->val j=d.optJSONObject("job");if(j!=null)Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Text(j.optString("id"));Text(j.optString("state"));Text(tr("প্রচেষ্টা: ","Attempts: ")+j.optInt("attempt_count"))
                if(!j.isNull("safe_error"))Text(j.optString("safe_error"),color=MaterialTheme.colorScheme.error)
                if(!j.isNull("delivery_message_id"))Text(tr("সংরক্ষিত মেসেজ ID: ","Stored message ID: ")+j.optString("delivery_message_id"))
                if(!j.isNull("delivery_message_ids"))Text(j.optString("delivery_message_ids"))
                val attempts=d.optJSONArray("attempts");if(attempts!=null)for(i in 0 until attempts.length()){val a=attempts.optJSONObject(i)?:continue;Text(a.optString("outcome",tr("অপেক্ষমাণ","Pending")));if(!a.isNull("error_code"))Text(a.optString("error_code"))}
                Text(tr("রসিদটি স্বাধীনভাবে Telegram-এ যাচাই করা হয়নি।","Receipt has not been independently verified in Telegram."))
                TextButton(onClick={detail=null}){Text(tr("বন্ধ করুন","Close"))}
            }}}
            data.rows().forEach{j->
                Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(j.optString("state")+" • "+j.optString("id").take(8))
                    OutlinedButton(enabled=!working,onClick={run{jobLookup=j.optString("id");detail=null;detail=api.call("/jobs/$jobLookup/detail")}}){Text(tr("বিস্তারিত","Details"))}
                    if(j.optString("state") in listOf("queued","leased","retry_wait"))OutlinedButton(enabled=!working,onClick={confirm=tr("এই অপেক্ষমাণ জব বাতিল করবেন?","Cancel this pending job?") to {api.call("/jobs/${j.optString("id")}/cancel","POST",JSONObject());detail=null;reload()}}){Text(tr("বাতিল","Cancel"))}
                }}
            }
        }
    }
    confirm?.let{(message,operation)->AlertDialog(onDismissRequest={confirm=null},title={Text(tr("নিশ্চিত করুন","Confirm"))},text={Text(message)},confirmButton={TextButton(enabled=!working,onClick={confirm=null;run(operation)}){Text(tr("নিশ্চিত","Confirm"))}},dismissButton={TextButton(onClick={confirm=null}){Text(tr("ফিরে যান","Back"))}})}
}
