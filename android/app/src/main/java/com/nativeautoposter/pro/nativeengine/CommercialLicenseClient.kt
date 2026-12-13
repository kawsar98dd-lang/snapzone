package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.net.URL
import java.security.SecureRandom
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Future commercial-only adapter. No UI calls this yet. Do not pass user/server-supplied
 * trust roots or origin: these must be reviewed release constants. No production config exists.
 * Blocking IO; future caller must use Dispatchers.IO. One process-wide request at a time. */
internal class CommercialLicenseClient(context:Context,private val origin:String,
                                       trustedSpki:Map<String,ByteArray>) {
    private val app=context.applicationContext
    private val verifier=LicenseVerifier(trustedSpki)
    private val store=CommercialEnrollmentStore(app)
    private val random=SecureRandom()
    @Volatile private var registry:LicensedRegistry?=null
    private var registryBinding:LicenseBinding?=null
    init{
        val uri=java.net.URI(origin)
        require(uri.scheme=="https"&&uri.host!=null&&uri.userInfo==null&&uri.path.isEmpty()&&uri.query==null&&uri.fragment==null&&uri.port in setOf(-1,443))
        require(trustedSpki.isNotEmpty())
    }
    private fun nonce()=ByteArray(32).also{random.nextBytes(it)}
    private fun timestamp()=System.currentTimeMillis()/1000L
    private fun strictUuid(s:String)=UUID.fromString(s).also{require(it.toString()==s)}
    private fun exact(obj:JSONObject,vararg keys:String)=obj.length()==keys.size&&keys.all{obj.has(it)}
    /** Never follow redirects; bounded body/response and default platform TLS verification.
     * No request/response logging or automatic retry. 30s RTT is independently checked for leases. */
    private fun post(path:String,request:JSONObject,expectedStatus:Int):JSONObject {
        require(path=="/v1/activate"||path=="/v1/renew"||path=="/v1/recover")
        val body=request.toString().toByteArray(Charsets.UTF_8)
        require(body.size<=4096)
        val conn=URL(origin+path).openConnection() as HttpsURLConnection
        try{
            conn.instanceFollowRedirects=false
            conn.useCaches=false;conn.connectTimeout=10_000;conn.readTimeout=10_000
            conn.requestMethod="POST";conn.doOutput=true
            conn.setRequestProperty("Content-Type","application/json")
            conn.setRequestProperty("Accept","application/json")
            conn.setRequestProperty("Cache-Control","no-store")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use{it.write(body)}
            val status=conn.responseCode
            if(status==429)error("RATE_LIMIT")
            check(status==expectedStatus){"REQUEST_DENIED_OR_UNCONFIRMED"}
            check(conn.contentType?.substringBefore(';')?.trim()?.equals("application/json",true)==true){"RESPONSE"}
            val bytes=conn.inputStream.use{input->
                val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(512)
                while(out.size()<4097){
                    val n=input.read(buffer,0,minOf(buffer.size,4097-out.size()))
                    if(n<0)break
                    check(n>0);out.write(buffer,0,n)
                }
                out.toByteArray()
            }
            try{check(bytes.size in 1..4096){"RESPONSE"};return JSONObject(String(bytes,Charsets.UTF_8))}
            finally{bytes.fill(0)}
        }finally{body.fill(0);conn.disconnect()}
    }
    /** Explicit activation only; once dispatched, uncertain result requires owner recovery.
     * Never stores code, never opens a Telegram session. Binding alone is not authorization. */
    fun activate(code:String):LicenseBinding=synchronized(lock){
        require(CommercialDeviceProof.validCode(code))
        val before=store.initialize()
        check(!before.pending&&before.binding==null){"ENROLLMENT_BLOCKED"}
        val challenge=nonce();val at=timestamp()
        try{
            val proof=CommercialDeviceProof.activation(code,before.device,before.fingerprint,challenge,at)
            val request=JSONObject().put("code",code).put("device",before.device.toString())
                .put("nonce",CommercialDeviceProof.b64(challenge)).put("timestamp",at)
                .put("spki",CommercialDeviceProof.b64(store.publicKey(before)))
                .put("signature",CommercialDeviceProof.b64(store.sign(before,proof)))
            val pending=store.markPending(before)
            val response=post("/v1/activate",request,201)
            check(exact(response,"binding"))
            val b=response.getJSONObject("binding")
            check(exact(b,"customer","license","device","fingerprint"))
            val binding=LicenseBinding(strictUuid(b.getString("customer")),strictUuid(b.getString("license")),
                strictUuid(b.getString("device")),b.getString("fingerprint"))
            store.bind(pending,binding)
            binding
        }finally{challenge.fill(0)}
    }
    /** A pending activation may have committed on the server. Recover only the
     * existing binding for this exact key and UUID, never send the old grant again. */
    fun recover():LicenseBinding=synchronized(lock){
        val pending=store.load()
        check(pending.pending&&pending.binding==null){"RECOVERY_BLOCKED"}
        val challenge=nonce();val at=timestamp()
        try{
            val proof=CommercialDeviceProof.recovery(pending.device,pending.fingerprint,challenge,at)
            val request=JSONObject().put("device",pending.device.toString())
                .put("nonce",CommercialDeviceProof.b64(challenge)).put("timestamp",at)
                .put("spki",CommercialDeviceProof.b64(store.publicKey(pending)))
                .put("signature",CommercialDeviceProof.b64(store.sign(pending,proof)))
            val response=post("/v1/recover",request,200)
            check(exact(response,"binding"))
            val b=response.getJSONObject("binding")
            check(exact(b,"customer","license","device","fingerprint"))
            val binding=LicenseBinding(strictUuid(b.getString("customer")),strictUuid(b.getString("license")),
                strictUuid(b.getString("device")),b.getString("fingerprint"))
            store.bind(pending,binding)
            binding
        }finally{challenge.fill(0)}
    }
    /** Explicit reservation only; check lease and encrypted binding again at action time.
     * No native session is opened here. No deletion or automatic reuse of parked slots. */
    fun reserveSlot():Boolean=synchronized(lock){
        val binding=store.load().binding ?: return@synchronized false
        if(registryBinding!=binding)return@synchronized false
        registry?.reserve(SystemClock.elapsedRealtime())!=null
    }
    /** The main-thread owner excludes all native sessions and new admission while
     * this IO action runs. Only a never-initialized reserved slot can be released. */
    fun releaseUnusedSlot(scope:AccountScope):Boolean=synchronized(lock){
        val binding=store.load().binding?:return@synchronized false
        if(registryBinding!=binding||scope.customer!=binding.customer||scope.license!=binding.license)return@synchronized false
        val r=registry?:return@synchronized false
        r.releaseUnused(scope,SystemClock.elapsedRealtime()){
            NativeVault(app,scope).neverInitialized()&&
                listOf(
                    java.io.File(app.noBackupFilesDir,"owner-post-journal-v1/"+scope.slot),
                    java.io.File(app.noBackupFilesDir,"hybrid-draft-v1/"+scope.namespace())
                ).all{java.nio.file.Files.notExists(it.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)}
        }
    }
    /** Registry-only retirement; never delete a session directory, journal or Keystore alias. */
    fun releaseLoggedOutSlot(proof:CommercialLogoutProof):Boolean=synchronized(lock){
        val binding=store.load().binding?:return@synchronized false
        val scope=proof.scope
        if(registryBinding!=binding||scope.customer!=binding.customer||scope.license!=binding.license)return@synchronized false
        val r=registry?:return@synchronized false
        r.releaseLoggedOut(proof,SystemClock.elapsedRealtime()){
            NativeVault(app,scope).boundId()==proof.accountId&&
                OwnerPostRules.canStart(OwnerPostJournal(app,scope.slot).history(proof.accountId).firstOrNull())
        }
    }
    /** Fresh online proof and signed lease per call. No cached token or wall-clock trust.
     * Failure invalidates this adapter's current authorization; no automatic retry.
     * Registry persistence applies strictly increasing lease revision before use. */
    fun renew():Boolean=synchronized(lock){
        registry?.invalidate()
        val record=store.load()
        val binding=checkNotNull(record.binding){"ENROLLMENT_REQUIRED"}
        check(!record.pending)
        if(registry==null){
            registry=LicensedRegistry(AccountRegistry(binding.customer,binding.license,
                EncryptedRegistryStore(app,binding.customer,binding.license)),binding)
            registryBinding=binding
        }
        check(registryBinding==binding){"STORAGE"}
        val challenge=nonce();val at=timestamp()
        try{
            val proof=CommercialDeviceProof.renewal(binding,challenge,at)
            val q=JSONObject().put("customer",binding.customer.toString()).put("license",binding.license.toString())
                .put("device",binding.device.toString()).put("nonce",CommercialDeviceProof.b64(challenge))
                .put("timestamp",at).put("spki",CommercialDeviceProof.b64(store.publicKey(record)))
                .put("signature",CommercialDeviceProof.b64(store.sign(record,proof)))
            val sent=SystemClock.elapsedRealtime()
            val response=post("/v1/renew",q,200)
            val received=SystemClock.elapsedRealtime()
            if(!exact(response,"lease"))return@synchronized false
            val verified=verifier.verify(response.getString("lease"),binding,challenge,sent,received)?:return@synchronized false
            checkNotNull(registry).accept(verified,received)
        }finally{challenge.fill(0)}
    }
    /** Read-only local status. Never creates keys or trusts a saved token. */
    fun status():CommercialLicenseStatus=synchronized(lock){
        val record=store.loadExisting() ?: return@synchronized CommercialLicenseStatus(EnrollmentPhase.NEW)
        when {
            record.pending -> CommercialLicenseStatus(EnrollmentPhase.PENDING)
            record.binding==null -> CommercialLicenseStatus(EnrollmentPhase.NEW)
            else -> CommercialLicenseStatus(EnrollmentPhase.BOUND,
                registry?.takeIf{registryBinding==record.binding}?.view(SystemClock.elapsedRealtime()))
        }
    }
    /** Read-only in-memory admission. The UI owner serializes network/slot actions
     * against session startup. No network or Keystore reads on the main thread. */
    fun eligibleSlots():List<AccountSlot> = registry?.eligibleSlots(SystemClock.elapsedRealtime())?:emptyList()
    fun canStart(scope:AccountScope):Boolean = registry?.canStart(scope,SystemClock.elapsedRealtime())==true
    fun remainingMillis(scope:AccountScope):Long {
        val r=registry?:return 0
        val now=SystemClock.elapsedRealtime()
        if(!r.canStart(scope,now))return 0
        return (r.view(now)?.secondsRemaining?:0L)*1000L
    }
    /** Native GetMe only, on IO. Binding and registry must match; vault mismatch fails closed.
     * No old owner catalog or legacy session is adopted. */
    fun verifyNativeIdentity(scope:AccountScope,id:Long):Boolean=synchronized(lock){
        val b=store.load().binding ?: return@synchronized false
        if(b!=registryBinding||scope.customer!=b.customer||scope.license!=b.license||id<=0)return@synchronized false
        val r=registry ?: return@synchronized false
        if(!r.canStart(scope,SystemClock.elapsedRealtime()))return@synchronized false
        val vault=NativeVault(app,scope)
        val old=vault.boundId()
        if(old!=null&&old!=id)return@synchronized false
        if(!r.verifyIdentity(scope,id,SystemClock.elapsedRealtime()))return@synchronized false
        try{
            vault.bind(id)
            val allowed=r.canStart(scope,SystemClock.elapsedRealtime())
            if(!allowed)r.disconnect(scope)
            allowed
        }catch(e:Exception){r.disconnect(scope);throw e}
    }
    fun disconnect(scope:AccountScope){registry?.disconnect(scope)}
    fun invalidate(){registry?.invalidate()}
    /** Future dispatch authorization only. No provider send or schedule is implemented. */
    fun permitsOperation(scope:AccountScope,operation:CommercialOperation):Boolean =
        registry?.permitsOperation(scope,operation,SystemClock.elapsedRealtime())==true
    // No customer posting, scheduling or group operations exposed by this batch.
    companion object{private val lock=Any()}
}
