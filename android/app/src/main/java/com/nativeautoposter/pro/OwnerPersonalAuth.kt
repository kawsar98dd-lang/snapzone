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
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.net.Proxy
import java.security.MessageDigest
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.*

// Direct TLS to the owner's explicitly identified test worker, never to Cloudflare API.
private class OwnerTransport(raw:String, fingerprint:String) {
    private val origin=URI(raw.trim().trimEnd('/')).also {
        require(it.scheme=="https"&&it.host!=null&&it.userInfo==null&&it.query==null&&it.fragment==null&&it.path.isNullOrEmpty())
    }.toASCIIString()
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
            conn.sslSocketFactory=tls.socketFactory;conn.instanceFollowRedirects=false;conn.connectTimeout=8000;conn.readTimeout=45000
            conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json");conn.setRequestProperty("Authorization","Bearer $token")
            val bytes=body.toString().toByteArray(Charsets.UTF_8);conn.setFixedLengthStreamingMode(bytes.size)
            try{conn.outputStream.use{it.write(bytes)}}finally{bytes.fill(0)}
            val status=conn.responseCode
            val stream=if(status in 200..299)conn.inputStream else conn.errorStream
            val text=stream?.use{val buf=ByteArray(4096);val out=java.io.ByteArrayOutputStream();while(true){val n=it.read(buf);if(n<0)break;require(out.size()+n<=4096);out.write(buf,0,n)};out.toString("UTF-8") }?:"{}"
            val result=JSONObject(text)
            if(status !in 200..299)throw IllegalStateException("Owner authorization failed")
            result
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
        OutlinedTextField(origin,{origin=it.take(250)},label={Text("Owner HTTPS worker URL")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!working)
        OutlinedTextField(fingerprint,{fingerprint=it.take(95)},label={Text("TLS certificate SHA-256")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!working)
        OutlinedTextField(invitation,{invitation=it.take(128)},label={Text(tr("একবারের Owner invitation","One-time owner invitation"))},visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),enabled=!working)
        OutlinedTextField(phone,{phone=it.take(16)},label={Text(tr("নিজের ফোন নম্বর","Own phone number"))},enabled=!working)
        Row{Checkbox(consent,{consent=it},enabled=!working);Text(tr("নিজের Worker-এ সেশন সংরক্ষণে সম্মত।","I consent to session storage on my own worker."))}
        Button(enabled=!working&&consent&&phone.isNotBlank()&&invitation.isNotBlank()&&fingerprint.isNotBlank(),onClick={run{
            try{val t=OwnerTransport(origin,fingerprint);val r=t.request("begin",invitation,JSONObject().put("phone",phone).put("consent",true));require(r.getString("state")=="code");challenge=r.getString("challenge");transport=t;state="code";message=""}catch(_:Exception){clear();state="failed";message=tr("সংযোগ যাচাই ব্যর্থ। নতুন অনুমোদিত সেশন শুরু করুন।","Connection verification failed. Start a new authorized session.")}finally{invitation="";phone=""}
        }}){Text(tr("কোড অনুরোধ","Request code"))}
    }else if(state=="code"||state=="password"){
        OutlinedTextField(secret,{secret=it.take(if(state=="code")8 else 256)},label={Text(if(state=="code")tr("Telegram কোড","Telegram code") else "2FA")},visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),enabled=!working)
        Button(enabled=!working&&secret.isNotBlank(),onClick={run{
            try{val action=state;val payload=JSONObject().put(action,secret);secret="";val r=requireNotNull(transport).request(action,challenge,payload);state=r.getString("state");require(state in setOf("password","connected"));if(state=="connected"){clear();message=tr("Worker সেশন সংরক্ষণ করেছে; পোস্টিং বন্ধ।","Worker stored session; posting remains disabled.")}}catch(_:Exception){clear();state="failed";message=tr("অনুমোদন ব্যর্থ। Telegram Devices যাচাই করুন।","Authorization failed. Check Telegram Devices.")}finally{secret=""}
        }}){Text(tr("যাচাই করুন","Verify"))}
        TextButton(enabled=!working,onClick={run{try{transport?.request("cancel",challenge,JSONObject())}finally{clear();state="failed"}}}){Text(tr("বাতিল","Cancel"))}
    }
    if(state=="failed"||state=="connected")Text(tr("Telegram → Settings → Devices থেকে সেশন যাচাই বা বাতিল করুন।","Verify or revoke the session in Telegram → Settings → Devices."))
    if(message.isNotBlank())Text(message)
}
