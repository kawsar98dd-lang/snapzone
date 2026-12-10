package com.nativeautoposter.pro

import androidx.compose.foundation.layout.*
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
fun OwnerPersonalAuth(working:Boolean,tr:(String,String)->String,run:(suspend ()->Unit)->Unit){
    var expanded by remember{mutableStateOf(false)}
    var origin by remember{mutableStateOf("")};var fingerprint by remember{mutableStateOf("")}
    var invitation by remember{mutableStateOf("")};var phone by remember{mutableStateOf("")}
    var consent by remember{mutableStateOf(false)};var secret by remember{mutableStateOf("")}
    var state by remember{mutableStateOf("new")};var challenge by remember{mutableStateOf("")}
    var transport by remember{mutableStateOf<OwnerTransport?>(null)}
    var message by remember{mutableStateOf("")}
    fun clear(){secret="";invitation="";phone="";challenge="";transport=null;consent=false}
    OutlinedButton(enabled=!working,onClick={if(expanded){clear();state="new"};expanded=!expanded}){Text(tr("নিজস্ব Worker সংযোগ পরীক্ষা (পরীক্ষামূলক)","Owner worker connection test (experimental)"))}
    if(!expanded)return
    Text(tr("শুধু নিজের অ্যাকাউন্ট ও নিজের নিয়ন্ত্রিত Worker। OTP/2FA Cloudflare-এ যায় না। Worker সেশন ব্যবহার করতে পারে। সংযোগ সফল হলেও পোস্টিং চালু হবে না।","Only your own account and worker. OTP/2FA is not sent to Cloudflare. The worker can use the saved session. A successful connection does not enable posting."),color=MaterialTheme.colorScheme.error)
    if(state=="new"){
        val valid=ClientRules.ownerAuthInput(origin,fingerprint,invitation,phone)
        OutlinedTextField(origin,{origin=it.take(250)},label={Text("Owner HTTPS worker URL")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!working)
        OutlinedTextField(fingerprint,{fingerprint=it.take(95)},label={Text("TLS certificate SHA-256")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!working)
        OutlinedTextField(invitation,{invitation=it.take(128)},label={Text(tr("একবারের Owner invitation","One-time owner invitation"))},visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),enabled=!working)
        OutlinedTextField(phone,{phone=it.take(16)},label={Text(tr("নিজের ফোন নম্বর","Own phone number"))},enabled=!working)
        Row{Checkbox(consent,{consent=it},enabled=!working);Text(tr("নিজের Worker-এ সেশন সংরক্ষণে সম্মত।","I consent to session storage on my own worker."))}
        Button(enabled=!working&&consent&&valid,onClick={run{
            try{val t=OwnerTransport(origin,fingerprint);val r=t.request("begin",invitation,JSONObject().put("phone",phone).put("consent",true));require(r.getString("state")=="code");challenge=r.getString("challenge");transport=t;state="code";message=""}catch(e:Exception){clear();state="failed";message=ownerFailure(e,tr)}finally{invitation="";phone=""}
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
    if(state=="failed")TextButton(enabled=!working,onClick={clear();state="new";message=""}){Text(tr("নতুন অনুমোদিত সেশন প্রস্তুত করুন","Prepare a new authorized session"))}
}
