package com.nativeautoposter.pro

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.UUID

class SecureStore(context: Context) {
    private val prefs=context.getSharedPreferences("workspace",Context.MODE_PRIVATE)
    private val alias="native-poster-dev"
    private fun key():SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val k=ks.getKey(alias,null) as? SecretKey
        if(k!=null)return k
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    fun save(origin:String, session:JSONObject) {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key())
        val input=JSONObject().put("origin",origin).put("session",session).toString().toByteArray()
        val blob=cipher.iv+cipher.doFinal(input)
        check(prefs.edit().putString("encrypted",Base64.encodeToString(blob,Base64.NO_WRAP)).commit())
    }
    fun read():JSONObject?=try{
        val raw=prefs.getString("encrypted",null)
        if(raw==null)null else {
            val b=Base64.decode(raw,Base64.NO_WRAP);val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,b.copyOfRange(0,12)))
            JSONObject(String(cipher.doFinal(b.copyOfRange(12,b.size))))
        }
    }catch(_:Exception){clear();null}
    fun clear(){prefs.edit().clear().apply()}
}
class SafeError(val code:String):Exception(code)
class Api(private val store:SecureStore) {
    private val mutex=Mutex()
    var origin=""; private set
    @Volatile private var session:JSONObject?=null
    init { store.read()?.let{try{origin=ClientRules.origin(it.getString("origin"));session=it.getJSONObject("session")}catch(_:Exception){store.clear();origin="";session=null}} }
    val enrolled get()=session!=null
    private fun request(path:String,method:String,body:JSONObject?,token:String?,idempotency:String?,binary:ByteArray?=null,mime:String?=null,ifMatch:Int?=null,targetOrigin:String=origin):JSONObject {
        val conn=URL(targetOrigin+"/v1"+path).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false;conn.connectTimeout=12000;conn.readTimeout=12000;conn.requestMethod=method
            conn.useCaches=false;conn.setRequestProperty("Accept","application/json");if(token!=null)conn.setRequestProperty("Authorization","Bearer $token")
            if(idempotency!=null)conn.setRequestProperty("Idempotency-Key",idempotency)
            if(ifMatch!=null)conn.setRequestProperty("If-Match",ClientRules.version(ifMatch).toString())
            if(body!=null){conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json");conn.outputStream.use{it.write(body.toString().toByteArray())}}
            if(binary!=null){conn.doOutput=true;conn.setRequestProperty("Content-Type",requireNotNull(mime));conn.setFixedLengthStreamingMode(binary.size);conn.outputStream.use{it.write(binary)}}
            val status=conn.responseCode
            val stream=if(status in 200..299)conn.inputStream else conn.errorStream
            val text=stream?.use{String(it.readNBytesCompat(1024*1024),Charsets.UTF_8)}?:"{}"
            if(status !in 200..299){
                val code=runCatching{JSONObject(text).optJSONObject("error")?.optString("code")}.getOrNull()
                throw SafeError(code?.takeIf{it.matches(Regex("[A-Z_]{1,64}"))}?:"API_ERROR")
            }
            val json=JSONObject(text)
            return json
        }finally{conn.disconnect()}
    }
    // Public, read-only API probe. No workspace tokens, no pairing, no mutation of origin/session.
    suspend fun probe(raw:String):String=withContext(Dispatchers.IO){
        val target=try{ClientRules.origin(raw)}catch(_:Exception){throw SafeError("INVALID_API_URL")}
        val response=request("/health","GET",null,null,null,targetOrigin=target)
        val version=response.optString("version")
        if(response.optString("status")!="development" || !response.has("production_ready") || response.optBoolean("production_ready",true) || !version.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+-[a-z0-9-]{1,40}")))throw SafeError("INVALID_API_RESPONSE")
        version
    }
    suspend fun enroll(raw:String,pairing:String):JSONObject=mutex.withLock { withContext(Dispatchers.IO){
        check(!enrolled);origin=ClientRules.origin(raw)
        val result=request("/enroll","POST",JSONObject().put("pairing_token",pairing).put("consent",true),null,null)
        persist(result);result
    }}
    suspend fun call(path:String,method:String="GET",body:JSONObject?=null,ifMatch:Int?=null):JSONObject=mutex.withLock { withContext(Dispatchers.IO){
        authorized(path,method,body,ifMatch=ifMatch)
    }}
    private fun authorized(path:String,method:String,body:JSONObject?,binary:ByteArray?=null,mime:String?=null,ifMatch:Int?=null):JSONObject {
        val current=session?:throw SafeError("AUTH_EXPIRED");val idem=if(method=="GET")null else UUID.randomUUID().toString()
        return try{request(path,method,body,current.getString("access_token"),idem,binary,mime,ifMatch)}catch(e:SafeError){
            if(e.code!="AUTH_EXPIRED")throw e
            val refreshed=try{request("/auth/refresh","POST",JSONObject().put("refresh_token",current.getString("refresh_token")),null,null)}catch(err:SafeError){if(err.code=="AUTH_EXPIRED"){session=null;store.clear()};throw err}
            if(refreshed.optString("deployment_id")!=current.optString("deployment_id")){session=null;store.clear();throw SafeError("AUTH_EXPIRED")}
            persist(refreshed);request(path,method,body,refreshed.getString("access_token"),idem,binary,mime,ifMatch)
        }
    }
    private fun persist(value:JSONObject){
        try{
            require(value.getString("access_token").isNotBlank() && value.getString("refresh_token").isNotBlank() && value.getString("deployment_id").isNotBlank())
            store.save(origin,value);session=value
        }catch(_:Exception){session=null;store.clear();throw SafeError("SESSION_STORAGE_FAILED")}
    }
    suspend fun forgetLocal()=mutex.withLock { withContext(Dispatchers.IO){session=null;store.clear();origin=""} }
    suspend fun upload(bytes:ByteArray,mime:String):JSONObject=mutex.withLock { withContext(Dispatchers.IO){
        require(bytes.isNotEmpty()&&bytes.size<=8*1024*1024)
        val sha=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
        val reserved=authorized("/media/init","POST",JSONObject().put("size_bytes",bytes.size).put("mime",mime).put("sha256",sha))
        val id=UUID.fromString(reserved.getString("id")).toString()
        authorized("/media/$id/upload","PUT",null,bytes,mime)
        authorized("/media/$id/complete","POST",JSONObject())
    }}
    suspend fun logout()=mutex.withLock { withContext(Dispatchers.IO){authorized("/auth/logout","POST",JSONObject());session=null;store.clear();origin=""} }
}
private fun java.io.InputStream.readNBytesCompat(max:Int):ByteArray {
    val out=java.io.ByteArrayOutputStream();val buf=ByteArray(4096);while(true){val n=read(buf);if(n<0)break;require(out.size()+n<=max);out.write(buf,0,n)};return out.toByteArray()
}
