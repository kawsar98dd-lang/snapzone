package com.nativeautoposter.pro

import android.os.Bundle
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.isSystemInDarkTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

class MainActivity:ComponentActivity(){
    private fun secureWindow(secure:Boolean){
        if(secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        secureWindow(true)
        if(Build.VERSION.SDK_INT>=33) setRecentsScreenshotEnabled(false)
        val debug=(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0
        val api=Api(SecureStore(this))
        setContent{App(api,debug,::secureWindow)}
    }
}
@Composable fun App(api:Api,debug:Boolean,setSecure:(Boolean)->Unit){
    val prefs=LocalContext.current.getSharedPreferences("ui_settings",Context.MODE_PRIVATE)
    var bn by remember{mutableStateOf(prefs.getBoolean("bn",true))}
    var theme by remember{mutableStateOf(prefs.getInt("theme_mode",if(prefs.getBoolean("dark",false))2 else 0).coerceIn(0,2))}
    var review by remember{mutableStateOf(debug)} // session-only; never enabled in staging/release
    LaunchedEffect(bn,theme){prefs.edit().putBoolean("bn",bn).putInt("theme_mode",theme).apply()}
    val tr:(String,String)->String={b,e->if(bn)b else e}
    val scope=rememberCoroutineScope(); var enrolled by remember{mutableStateOf(api.enrolled)}
    var page by remember{mutableStateOf("Home")}; var url by remember{mutableStateOf("")};var pair by remember{mutableStateOf("")};var consent by remember{mutableStateOf(false)};var working by remember{mutableStateOf(false)};var msg by remember{mutableStateOf("")};var data by remember{mutableStateOf<JSONObject?>(null)};var draft by remember{mutableStateOf("")}
    var forgetConfirm by remember{mutableStateOf(false)}
    var menuExpanded by remember{mutableStateOf(false)}
    var diagnostic by remember{mutableStateOf("NOT_CHECKED")}
    var diagnosticVersion by remember{mutableStateOf("")}
    var diagnosticUrl by remember{mutableStateOf("")}
    var lastFailure by remember{mutableStateOf("NONE")}
    val secure=ClientRules.secureScreen(debug,review,enrolled,page,(if(page=="Diagnostics")diagnosticUrl.isNotBlank() else !enrolled&&(url.isNotBlank()||pair.isNotBlank())),working||forgetConfirm)
    SideEffect { if(secure)setSecure(true) }
    // Never clear protection during the same composition that removes sensitive content.
    LaunchedEffect(secure,page,enrolled,working){if(!secure){withFrameNanos{};withFrameNanos{};setSecure(false)}}
    DisposableEffect(Unit){onDispose{setSecure(true)}}
    fun run(op:suspend ()->Unit){if(working)return;setSecure(true);working=true;msg="";scope.launch{try{op()}catch(e:CancellationException){throw e}catch(e:SafeError){lastFailure=ClientRules.safeFailure(e.code);msg=when(e.code){
        "INVALID_SCHEDULE_TIME"->tr("ভবিষ্যতের সঠিক ঢাকা সময় দিন (এক বছরের মধ্যে)।","Enter a valid future Dhaka time within one year.")
        "CONFLICT"->tr("রেকর্ড বদলেছে বা কাজ অসম্পূর্ণ। রিফ্রেশ করে যাচাই করুন।","Record changed or operation incomplete. Refresh and verify.")
        "AUTH_EXPIRED"->tr("সেশন শেষ হয়েছে। আবার সংযোগ করুন।","Session expired. Enroll again.")
        "SESSION_STORAGE_FAILED"->tr("নিরাপদ স্টোরেজে সংযোগ সংরক্ষণ ব্যর্থ।","Secure session storage failed.")
        else->ClientRules.safeFailure(e.code)
    }}catch(e:Exception){lastFailure=networkFailure(e);msg=tr("সংযোগ বা কাজ ব্যর্থ। পুনরায় পাঠানোর আগে Activity ও সংশ্লিষ্ট রেকর্ড যাচাই করুন।","Connection or operation failed. Check Activity and relevant records before retrying.")}finally{enrolled=api.enrolled;if(!enrolled){data=null;draft="";if(page!="Diagnostics")page="Home"};working=false}}}
    val routes=mapOf("Home" to "/dashboard","Accounts" to "/accounts","Groups" to "/groups","Posts" to "/posts","Schedule" to "/schedules","Activity" to "/jobs","Analytics" to "/analytics","Subscription" to "/subscription","Payments" to "/payments","Health" to "/system/health","Templates" to "/templates","Media" to "/media","Schedule history" to "/scheduler/runs")
    fun load(p:String){if(working)return;setSecure(true);page=p;menuExpanded=false;data=null;if(!enrolled)return;routes[p]?.let{path->run{data=api.call(path)}}}
    LaunchedEffect(Unit){if(api.enrolled)load("Home")}
    val dark=theme==2||(theme==0&&isSystemInDarkTheme())
    val colors=if(dark)darkColorScheme(primary=Color(0xFFADC6FF),secondary=Color(0xFF80D8C3),surface=Color(0xFF101827),surfaceVariant=Color(0xFF222D40)) else lightColorScheme(primary=Color(0xFF2455A6),secondary=Color(0xFF00796B),surface=Color(0xFFF6F8FC),surfaceVariant=Color(0xFFE5ECF8))
    MaterialTheme(colorScheme=colors){Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=16.dp).verticalScroll(rememberScrollState()).padding(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Card(colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.primaryContainer),shape=RoundedCornerShape(24.dp),modifier=Modifier.fillMaxWidth()){
                Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text("NATIVE  /  PRO",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("AutoPoster",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(tr("এক মালিক · একটি ডিপ্লয়মেন্ট","One owner · One deployment"),style=MaterialTheme.typography.bodyMedium)
                    Text(tr("V10.2 · পরীক্ষামূলক · লাইভ যাচাই বাকি","V10.2 · Development · Live validation pending"),style=MaterialTheme.typography.labelMedium)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={bn=!bn},modifier=Modifier.weight(1f)){Text(if(bn)"English" else "বাংলা")}
                OutlinedButton(onClick={theme=(theme+1)%3},modifier=Modifier.weight(1f)){Text(when(theme){1->tr("লাইট","Light");2->tr("ডার্ক","Dark");else->tr("সিস্টেম","System")})}
            }
            if(debug){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Switch(checked=review,onCheckedChange={setSecure(true);review=it})
                    Column(Modifier.weight(1f)){Text(tr("UI স্ক্রিনশট","UI screenshots"),fontWeight=FontWeight.SemiBold);Text(tr("শুধু নিরাপদ পর্যালোচনা স্ক্রিন; গোপন তথ্য শেয়ার করবেন না।","Review screens only; never share private information."),style=MaterialTheme.typography.bodySmall)}
                }
            }
            OutlinedButton(enabled=!working,onClick={if(page=="Diagnostics"){load("Home")}else {pair="";load("Diagnostics")}},modifier=Modifier.fillMaxWidth()){Text(if(page=="Diagnostics")tr("হোমে ফিরুন","Back to home") else tr("সহায়তা ও ডায়াগনস্টিকস","Help & diagnostics"))}
            if(page=="Diagnostics"){
                DiagnosticsPanel(tr,working,enrolled,secure,lastFailure,diagnostic,diagnosticVersion,diagnosticUrl,api.origin,{setSecure(true);diagnosticUrl=it.take(250);diagnostic="NOT_CHECKED";diagnosticVersion=""}, {diagnosticUrl=""}, {
                    run{diagnostic="CHECKING";diagnosticVersion="";try{val result=api.probe(if(enrolled)api.origin else diagnosticUrl);diagnosticVersion=result;diagnostic="API_REACHABLE"}catch(e:CancellationException){throw e}catch(e:Exception){diagnostic=networkFailure(e)}}
                })
            }else if(!enrolled){
                Text(tr("নিজস্ব ওয়ার্কস্পেস যুক্ত করুন","Enroll your workspace"),style=MaterialTheme.typography.titleLarge)
                OutlinedTextField(value=url,onValueChange={setSecure(true);url=it.take(250)},label={Text("HTTPS API URL")},singleLine=true,enabled=!working,modifier=Modifier.fillMaxWidth())
                OutlinedTextField(value=pair,onValueChange={setSecure(true);pair=it.take(512)},label={Text(tr("একবার ব্যবহারযোগ্য কোড","One-time pairing code"))},visualTransformation=PasswordVisualTransformation(),enabled=!working,modifier=Modifier.fillMaxWidth())
                Row{Checkbox(checked=consent,onCheckedChange={consent=it},enabled=!working);Text(tr("আমি এই ওয়ার্কস্পেস ব্যবহার করতে সম্মত। এটি লাইভ Telegram অনুমোদন নয়।","I consent to workspace enrollment. This is not live Telegram authorization."))}
                Button(enabled=consent&&!working&&url.isNotBlank()&&pair.isNotBlank(),onClick={run{try{api.enroll(url,pair)}finally{pair=""};url="";enrolled=true;page="Home";data=api.call("/dashboard")}},modifier=Modifier.fillMaxWidth()){Text(tr("সংযুক্ত করুন","Enroll"))}
            }else{
                val names=mapOf("Home" to "হোম","Posts" to "পোস্ট","Schedule" to "শিডিউল","Profile" to "প্রোফাইল","Accounts" to "অ্যাকাউন্ট","Groups" to "গ্রুপ","Activity" to "অ্যাক্টিভিটি","Analytics" to "বিশ্লেষণ","Subscription" to "সাবস্ক্রিপশন","Payments" to "পেমেন্ট","Health" to "সিস্টেম","Templates" to "টেমপ্লেট","Media" to "মিডিয়া","Schedule history" to "শিডিউল ইতিহাস")
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    for(p in listOf("Home","Posts","Schedule")){
                        if(page==p)Button(enabled=!working,onClick={load(p)},modifier=Modifier.weight(1f),contentPadding=PaddingValues(6.dp)){Text(if(bn)names[p]?:p else p)}
                        else OutlinedButton(enabled=!working,onClick={load(p)},modifier=Modifier.weight(1f),contentPadding=PaddingValues(6.dp)){Text(if(bn)names[p]?:p else p)}
                    }
                }
                OutlinedButton(enabled=!working,onClick={menuExpanded=!menuExpanded},modifier=Modifier.fillMaxWidth()){Text(if(menuExpanded)tr("মেনু বন্ধ","Close menu")else tr("সকল ফিচার","All features"))}
                if(menuExpanded){
                    val pages=listOf("Accounts","Groups","Templates","Activity","Analytics","Health","Subscription","Media","Schedule history","Payments","Profile")
                    pages.chunked(2).forEach{row->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){row.forEach{p->OutlinedButton(enabled=!working,onClick={load(p)},modifier=Modifier.weight(1f)){Text(if(bn)names[p]?:p else p)}};if(row.size==1)Spacer(Modifier.weight(1f))}}
                }
                Text(if(bn)names[page]?:page else page,style=MaterialTheme.typography.titleLarge)
                if(page=="Accounts")Text(tr("সাধারণ API ব্যক্তিগত Telegram লগইন গ্রহণ করে না। নিজস্ব Worker-এর আলাদা পরীক্ষা ঐচ্ছিক।","The standard API rejects personal Telegram login. A separate owner worker experiment is optional."))
                if(page=="Profile"){
                    Text(tr("সংযুক্ত API: ","Connected API: ")+api.origin)
                    Button(enabled=!working,onClick={run{api.logout();data=null;enrolled=false;page="Home"}}){Text(tr("ডিভাইস লগআউট","Logout device"))}
                    OutlinedButton(enabled=!working,onClick={setSecure(true);forgetConfirm=true}){Text(tr("শুধু ফোনের সংযোগ মুছুন","Forget connection on this phone"))}
                    if(forgetConfirm)AlertDialog(onDismissRequest={forgetConfirm=false},title={Text(tr("স্থানীয় সংযোগ মুছবেন?","Forget local connection?"))},text={Text(tr("এতে সার্ভারের ডিভাইস টোকেন বা Telegram সেশন বাতিল হবে না। মালিকের সার্ভার থেকে আলাদা করে বাতিল করুন।","This will not revoke the server device or Telegram session. Revoke separately on the owner server."))},confirmButton={TextButton(enabled=!working,onClick={forgetConfirm=false;run{api.forgetLocal();data=null;enrolled=false;page="Home"}}){Text(tr("মুছুন","Forget"))}},dismissButton={TextButton(onClick={forgetConfirm=false}){Text(tr("বাতিল","Cancel"))}})
                }
                if(page=="Posts"){
                    OutlinedTextField(value=draft,onValueChange={if(it.length<=4096)draft=it},label={Text(tr("টেক্সট পোস্ট","Text draft"))},modifier=Modifier.fillMaxWidth(),minLines=3)
                    Button(enabled=!working&&draft.isNotBlank(),onClick={run{api.call("/posts","POST",JSONObject().put("body",draft));draft="";data=api.call("/posts");msg=tr("ড্রাফট সংরক্ষিত","Draft saved")}}){Text(tr("ড্রাফট সংরক্ষণ","Save draft"))}
                }
                WorkspaceActions(page,api,data,working,tr,::run,{routes[page]?.let{data=api.call(it)}})
                if(routes[page]!=null)OutlinedButton(enabled=!working,onClick={load(page)}){Text(tr("রিফ্রেশ","Refresh"))}
                if(page in setOf("Accounts","Groups")){
                    val cursor=data?.optString("next_cursor")?.let{runCatching{ClientRules.cursor(it)}.getOrNull()}
                    if(cursor!=null)OutlinedButton(enabled=!working,onClick={run{
                        val next=api.call(requireNotNull(routes[page])+"?cursor="+cursor)
                        val existing=data?.optJSONArray("items")?:org.json.JSONArray()
                        val incoming=next.optJSONArray("items")?:org.json.JSONArray()
                        val known=mutableSetOf<String>();val merged=org.json.JSONArray()
                        for(rows in listOf(existing,incoming))for(i in 0 until rows.length()){val item=rows.optJSONObject(i)?:continue;if(known.add(item.optString("id")))merged.put(item)}
                        data=next.put("items",merged)
                    }}){Text(tr("আরও দেখুন","Load more"))}
                }
                data?.let{d->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    if(page=="Home"){
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            MetricTile(tr("অ্যাকাউন্ট","Accounts"),d.optJSONObject("accounts")?.optInt("total")?:0,Modifier.weight(1f))
                            MetricTile(tr("গন্তব্য","Destinations"),d.optJSONObject("groups")?.optInt("total")?:0,Modifier.weight(1f))
                        }
                        val jobs=d.optJSONArray("jobs");if(jobs!=null)for(i in 0 until jobs.length()){val j=jobs.optJSONObject(i)?:continue;Text(j.optString("state")+": "+j.optInt("total"))}
                        Text(tr("লাইভ ডেলিভারি স্বাধীনভাবে যাচাই করা হয়নি।","Live delivery has not been independently verified."))
                    }else if(page=="Analytics"){
                        val items=d.optJSONArray("items");if(items==null||items.length()==0)Text(tr("কোনো জব নেই","No jobs"));if(items!=null)for(i in 0 until items.length()){val j=items.optJSONObject(i)?:continue;Text(j.optString("state")+": "+j.optInt("total"))}
                    }else if(page=="Health"){
                        val q=d.optJSONObject("queue");val scheduler=d.optJSONObject("scheduler")
                        Text(if(d.optBoolean("worker_online"))tr("Worker অনলাইন","Worker online") else tr("Worker অফলাইন","Worker offline"))
                        Text(tr("অপেক্ষমাণ জব","Due jobs")+": "+(q?.optInt("due")?:0))
                        Text(tr("অনিশ্চিত জব","Uncertain jobs")+": "+(q?.optInt("uncertain")?:0))
                        Text(tr("সিমুলেশন সম্পন্ন (বাস্তব পোস্ট নয়)","Simulations completed (not sent)")+": "+(q?.optInt("simulated")?:0))
                        Text(tr("বিলম্বিত শিডিউল","Overdue schedules")+": "+(scheduler?.optInt("overdue")?:0))
                    }else if(page=="Subscription"){
                        val ent=d.optJSONObject("entitlement");Text(tr("বাণিজ্যিক পোস্টিং বন্ধ","Commercial delivery disabled"),color=MaterialTheme.colorScheme.error)
                        Text(if(d.optBoolean("workspace_editing_enabled"))tr("ওয়ার্কস্পেস সম্পাদনা চালু","Workspace editing enabled") else tr("ওয়ার্কস্পেস সম্পাদনা বন্ধ","Workspace editing locked"))
                        if(ent==null)Text(tr("যাচাইকৃত লাইসেন্স নেই","No verified license")) else {Text(tr("প্ল্যান: ","Plan: ")+ent.optString("plan"));Text(tr("মেয়াদ: ","Subscription expiry: ")+java.time.Instant.ofEpochSecond(ent.optLong("subscription_expires_at")).atZone(java.time.ZoneId.of("Asia/Dhaka")).toLocalDateTime().toString())}
                    }else if(page=="Payments"){
                        val items=d.optJSONArray("items");if(items==null||items.length()==0)Text(tr("পেমেন্ট রেকর্ড নেই","No payment records"))
                        if(items!=null)for(i in 0 until items.length()){val p=items.optJSONObject(i)?:continue;Text(p.optString("channel")+" • "+p.optString("reference"));Text(tr("পরিমাণ (পয়সা): ","Amount (minor units): ")+p.optLong("amount_minor"));Text(when(p.optString("status")){"approved"->tr("অনুমোদিত","Approved");"rejected"->tr("প্রত্যাখ্যাত","Rejected");else->tr("যাচাই অপেক্ষমাণ","Pending")});HorizontalDivider()}
                    }else if(page=="Schedule history"){
                        val rows=d.optJSONArray("items");if(rows==null||rows.length()==0)Text(tr("কোনো ইতিহাস নেই","No history"))
                        if(rows!=null)for(i in 0 until rows.length()){
                            val item=rows.optJSONObject(i)?:continue
                            val outcome=when(item.optString("outcome")){
                                "queued"->tr("জব তৈরি","Jobs queued")
                                "missed"->tr("মিস হয়েছে","Missed")
                                "no_targets"->tr("অনুমোদিত লক্ষ্য নেই","No authorized targets")
                                else->tr("অবৈধ নিয়ম — বিরতি","Invalid rule — paused")
                            }
                            Text(outcome+" · "+item.optInt("job_count"));Text(java.time.Instant.ofEpochSecond(item.optLong("occurrence_at")).atZone(java.time.ZoneId.of("Asia/Dhaka")).toLocalDateTime().toString());HorizontalDivider()
                        }
                    }else{
                    val items=d.optJSONArray("items");if(items!=null){if(items.length()==0)Text(tr("কোনো তথ্য নেই","No records"));for(i in 0 until items.length()){val item=items.optJSONObject(i)?:continue;Text(item.optString("title",item.optString("name",item.optString("body",item.optString("state",item.optString("status","Record"))))));val status=item.optString("safe_error");if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.error);HorizontalDivider()}}else{d.keys().forEach{k->Text("$k: ${d.opt(k)}")}}
                    }
                }}}
            }
            if(working)LinearProgressIndicator(Modifier.fillMaxWidth());if(msg.isNotBlank())Card(colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant),modifier=Modifier.fillMaxWidth()){Text(msg,modifier=Modifier.padding(12.dp))}
        }
    }}
}
