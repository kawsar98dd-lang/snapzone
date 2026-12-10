package com.nativeautoposter.pro

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.net.Proxy
import java.security.MessageDigest
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.*

private class OwnerAuthFailure(val safeCode:String):Exception(safeCode)
private fun ownerFailure(e:Exception,tr:(String,String)->String):String {
    if(e is CancellationException)throw e
    val code=when(e){
        is OwnerAuthFailure->e.safeCode
        is javax.net.ssl.SSLException->"TLS_FAILURE"
        is java.net.SocketTimeoutException->"TIMEOUT"
        is java.io.IOException->"NETWORK_FAILURE"
        else->"INVALID_OR_UNAVAILABLE"
    }
    return when(code){
        "DENIED"->tr("মালিকের অনুমোদন বা আমন্ত্রণ মেলেনি।","Owner authorization or invitation did not match.")
        "EXPIRED"->tr("লগইনের সময়সীমা শেষ। নতুন অনুমোদিত সেশন প্রয়োজন।","Login expired. A new authorized session is required.")
        "TELEGRAM_CODE_UNAVAILABLE"->tr("Telegram কোড অনুরোধ গ্রহণ করেনি বা সাড়া দেয়নি। বারবার অনুরোধ করবেন না।","Telegram did not accept or complete the code request. Do not repeatedly retry.")
        "CODE_REJECTED_OR_UNAVAILABLE"->tr("কোড যাচাই ব্যর্থ বা মেয়াদ শেষ। Telegram Devices যাচাই করুন।","Code verification failed or expired. Check Telegram Devices.")
        "PASSWORD_REJECTED_OR_UNAVAILABLE"->tr("2FA যাচাই ব্যর্থ বা সাড়া পাওয়া যায়নি। Telegram Devices যাচাই করুন।","2FA verification failed or unavailable. Check Telegram Devices.")
        "ACCOUNT_ALREADY_CONNECTED"->tr("Worker-এ আগে থেকেই সেশন আছে। নতুন সেশন দিয়ে প্রতিস্থাপন করবেন না।","An existing session is present. Do not overwrite it.")
        "ACCOUNT_QUARANTINED"->tr("সেশন সুরক্ষার জন্য বন্ধ। Telegram Devices যাচাই প্রয়োজন।","Session quarantined. Review Telegram Devices.")
        "SESSION_SAVE_FAILED_REVOKE_IN_TELEGRAM","AUTHORIZATION_NOT_CONFIRMED"->tr("সেশন নিশ্চিত করা যায়নি। Telegram Devices থেকে যাচাই বা বাতিল করুন।","Session not confirmed. Verify or revoke it in Telegram Devices.")
        "TLS_FAILURE"->tr("HTTPS সার্টিফিকেট বা পরিচয় যাচাই ব্যর্থ।","HTTPS certificate or identity verification failed.")
        "TIMEOUT","NETWORK_FAILURE"->tr("Worker সংযোগ ব্যর্থ বা সময় শেষ। অনুমোদিত Worker-এর অবস্থা যাচাই করুন।","Worker unreachable or timed out. Check the approved worker.")
        else->tr("লগইন যাচাই অসম্পূর্ণ। নতুন চেষ্টা করার আগে Telegram Devices যাচাই করুন।","Login not confirmed. Check Telegram Devices before another attempt.")
    }
}

// Direct TLS to the owner's explicitly identified test worker, never to Cloudflare API.
private class OwnerTransport(raw:String, fingerprint:String) {
    private val origin=ClientRules.origin(raw)
    private val pin=fingerprint.replace(":","").lowercase().also{require(it.matches(Regex("[0-9a-f]{64}")))}
    private val tls=SSLContext.getInstance("TLS").apply {
        val factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(null as KeyStore?)}
        val delegate=factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        val manager=object:X509TrustManager {
            override fun getAcceptedIssuers():Array<X509Certificate> = delegate.acceptedIssuers
            override fun checkClientTrusted(chain:Array<X509Certificate>,authType:String)=delegate.checkClientTrusted(chain,authType)
            override fun checkServerTrusted(chain:Array<X509Certificate>,authType:String){
                delegate.checkServerTrusted(chain,authType)
                val actual=MessageDigest.getInstance("SHA-256").digest(chain.first().encoded).joinToString(""){"%02x".format(it.toInt() and 255)}
                if(actual!=pin)throw java.security.cert.CertificateException("Certificate pin mismatch")
            }
        }
        init(null,arrayOf<TrustManager>(manager),null)
    }
    suspend fun request(action:String,token:String,body:JSONObject):JSONObject=withContext(Dispatchers.IO){
        require(action in setOf("begin","code","password","cancel"))
        val conn=URL("$origin/$action").openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        try {
            conn.sslSocketFactory=tls.socketFactory;conn.instanceFollowRedirects=false;conn.connectTimeout=8000;conn.readTimeout=60000
            conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json");conn.setRequestProperty("Authorization","Bearer $token")
            val bytes=body.toString().toByteArray(Charsets.UTF_8);conn.setFixedLengthStreamingMode(bytes.size)
            try{conn.outputStream.use{it.write(bytes)}}finally{bytes.fill(0)}
            val status=conn.responseCode
            val stream=if(status in 200..299)conn.inputStream else conn.errorStream
            val text=stream?.use{val buf=ByteArray(4096);val out=java.io.ByteArrayOutputStream();while(true){val n=it.read(buf);if(n<0)break;require(out.size()+n<=4096);out.write(buf,0,n)};out.toString("UTF-8") }?:"{}"
            if(status !in 200..299){
                val safe=runCatching{ClientRules.ownerAuthError(JSONObject(text).optString("error"))}.getOrDefault("INVALID_OR_UNAVAILABLE")
                throw OwnerAuthFailure(safe)
            }
            JSONObject(text)
        }finally{conn.disconnect()}
    }
}

@Composable
fun OwnerPersonalAuth(working:Boolean,tr:(String,String)->String,run:(suspend ()->Unit)->Unit,onClose:()->Unit){
    var setup by remember{mutableStateOf("")}
    var phone by remember{mutableStateOf("")}
    var consent by remember{mutableStateOf(false)};var secret by remember{mutableStateOf("")}
    var state by remember{mutableStateOf("new")};var challenge by remember{mutableStateOf("")}
    var transport by remember{mutableStateOf<OwnerTransport?>(null)}
    var message by remember{mutableStateOf("")}
    fun clear(){secret="";setup="";phone="";challenge="";transport=null;consent=false}
    val canClose=!working&&state in setOf("new","failed","connected")
    Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,securePolicy=SecureFlagPolicy.SecureOn,usePlatformDefaultWidth=false)){
        Surface(modifier=Modifier.fillMaxWidth().padding(16.dp),shape=MaterialTheme.shapes.large){
            Column(Modifier.fillMaxWidth().heightIn(max=600.dp).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
    Text(tr("Telegram অ্যাকাউন্ট যুক্ত করুন","Connect Telegram account"),style=MaterialTheme.typography.headlineSmall)
    Text(tr("নিজের অনুমোদিত Worker-এর Setup Code ব্যবহার করুন। OTP/2FA সরাসরি Worker-এ যায়। সংযোগ মানেই পোস্টিং চালু নয়।","Use a setup code from your authorized worker. OTP/2FA goes directly to that worker. Connecting does not enable posting."),style=MaterialTheme.typography.bodySmall)
    Text(when(state){"code"->tr("ধাপ ২ · Telegram কোড","Step 2 · Telegram code");"password"->tr("ধাপ ৩ · 2FA","Step 3 · 2FA");"connected"->tr("সেশন সংরক্ষিত","Session stored");"failed"->tr("সংযোগ যাচাই বাকি","Connection not confirmed");else->tr("ধাপ ১ · সেটআপ","Step 1 · Setup")},style=MaterialTheme.typography.titleMedium)
    if(state=="new"){
        val config=runCatching{ClientRules.ownerSetup(setup)}.getOrNull()
        val valid=config!=null&&ClientRules.ownerAuthInput(config.origin,config.pin,config.invitation,phone)
        OutlinedTextField(setup,{setup=it.take(600)},label={Text(tr("একবারের Setup Code","One-time setup code"))},singleLine=true,modifier=Modifier.fillMaxWidth(),visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),enabled=!working,isError=setup.isNotBlank()&&config==null)
        if(config!=null)Text(tr("নির্ধারিত Worker: ","Configured worker: ")+config.origin,style=MaterialTheme.typography.bodySmall)
        else Text(tr("Worker প্রস্তুত হলে ব্যক্তিগত Setup Code পাবেন।","Get a private setup code after the worker is prepared."),style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(phone,{phone=it.take(16)},label={Text(tr("নিজের ফোন নম্বর (+880...)","Own phone number (+...)"))},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),enabled=!working)
        Row{Checkbox(consent,{consent=it},enabled=!working);Text(tr("নিজের Worker-এ সেশন সংরক্ষণে সম্মত।","I consent to session storage on my own worker."))}
        Button(enabled=!working&&consent&&valid,onClick={run{
            try{val c=requireNotNull(config);val t=OwnerTransport(c.origin,c.pin);val r=t.request("begin",c.invitation,JSONObject().put("phone",phone).put("consent",true));require(r.getString("state")=="code");challenge=r.getString("challenge");transport=t;state="code";message=""}catch(e:Exception){clear();state="failed";message=ownerFailure(e,tr)}finally{setup="";phone=""}
        }}){Text(tr("কোড অনুরোধ","Request code"))}
    }else if(state=="code"||state=="password"){
        OutlinedTextField(secret,{secret=it.take(if(state=="code")8 else 256)},label={Text(if(state=="code")tr("Telegram কোড","Telegram code") else "2FA")},visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),enabled=!working)
        Button(enabled=!working&&if(state=="code")secret.matches(Regex("[0-9]{4,8}")) else secret.isNotEmpty(),onClick={run{
            try{val action=state;val payload=JSONObject().put(action,secret);secret="";val r=requireNotNull(transport).request(action,challenge,payload);state=r.getString("state");require(state in setOf("password","connected"));if(state=="connected"){clear();message=tr("Worker সেশন সংরক্ষণ করেছে; পোস্টিং বন্ধ।","Worker stored session; posting remains disabled.")}}catch(e:Exception){clear();state="failed";message=ownerFailure(e,tr)}finally{secret=""}
        }}){Text(tr("যাচাই করুন","Verify"))}
        TextButton(enabled=!working,onClick={run{try{transport?.request("cancel",challenge,JSONObject())}finally{clear();state="failed"}}}){Text(tr("বাতিল","Cancel"))}
    }
    if(state=="failed"||state=="connected")Text(tr("Telegram → Settings → Devices থেকে সেশন যাচাই বা বাতিল করুন।","Verify or revoke the session in Telegram → Settings → Devices."))
    if(message.isNotBlank())Text(message)
    if(state=="failed")TextButton(enabled=!working,onClick={clear();state="new";message=""}){Text(tr("নতুন Setup Code ব্যবহার করুন","Use a new setup code"))}
    if(canClose)TextButton(onClick={clear();onClose()}){Text(tr("বন্ধ করুন","Close"))}
            }
        }
    }
}
