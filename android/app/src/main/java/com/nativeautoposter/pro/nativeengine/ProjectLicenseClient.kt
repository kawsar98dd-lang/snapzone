package com.nativeautoposter.pro.nativeengine

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Staged V2 adapter. Trust/origin/project must be release-pinned, never supplied by a response.
 * Not wired to native admission or UI. No session or send operation here. IO thread only. */
internal class ProjectLicenseClient(context:Context,private val project:String,private val origin:String, trustedSpki:Map<String,ByteArray>,private val foregroundGate:ProjectForegroundGate){
    private val appContext=context.applicationContext
    private val store=CommercialEnrollmentStore(appContext,project)
    private val verifier=ProjectLeaseVerifier(trustedSpki)
    private val random=SecureRandom()
    private var lease:ProjectLease?=null
    private var leaseEpoch:Long?=null
    private var highestSequence=0L
    init{
        require(ProjectLicenseProtocol.validProject(project)&&trustedSpki.isNotEmpty())
        val u=URI(origin);require(u.scheme=="https"&&u.host!=null&&u.userInfo==null&&u.path.isEmpty()&&u.query==null&&u.fragment==null&&u.port in setOf(-1,443))
    }
    private fun uuid(s:String)=UUID.fromString(s).also{require(it.toString()==s)}
    private fun exact(o:JSONObject,vararg keys:String)=o.length()==keys.size&&keys.all{o.has(it)}
    private fun post(path:String,body:JSONObject,status:Int):JSONObject{
        require(path in setOf("/v2/activate","/v2/recover","/v2/renew","/v2/slots/allocate","/v2/slots/check","/v2/slots/release-request","/v2/slots/list","/v2/identity/bind","/v2/identity/check"))
        val bytes=body.toString().toByteArray(Charsets.UTF_8);require(bytes.size<=4096)
        val conn=URL(origin+path).openConnection() as HttpsURLConnection
        try{
            conn.instanceFollowRedirects=false;conn.useCaches=false;conn.connectTimeout=10_000;conn.readTimeout=10_000
            conn.requestMethod="POST";conn.doOutput=true
            conn.setRequestProperty("Content-Type","application/json");conn.setRequestProperty("Accept","application/json");conn.setRequestProperty("Cache-Control","no-store")
            conn.setFixedLengthStreamingMode(bytes.size);conn.outputStream.use{it.write(bytes)}
            check(conn.responseCode==status){"REQUEST_DENIED_OR_UNCONFIRMED"}
            check(conn.contentType?.substringBefore(';')?.trim()?.equals("application/json",true)==true)
            val response=conn.inputStream.use{input->val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(512);while(out.size()<8193){val n=input.read(buffer,0,minOf(buffer.size,8193-out.size()));if(n<0)break;check(n>0);out.write(buffer,0,n)};out.toByteArray()}
            try{check(response.size in 1..8192);return JSONObject(String(response,Charsets.UTF_8))}finally{response.fill(0)}
        }finally{bytes.fill(0);conn.disconnect()}
    }
    private fun binding(r:EnrollmentRecord):ProjectBinding {
        val b=checkNotNull(r.binding);check(!r.pending)
        return ProjectBinding(project,b.customer,b.license,b.device,b.fingerprint)
    }
    private fun request(r:EnrollmentRecord,purpose:String,n:ByteArray,code:String?=null,slot:String?=null,identity:Long?=null):JSONObject{
        val at=System.currentTimeMillis()/1000
        val proof=ProjectLicenseProtocol.proof(purpose,project,r.device,r.fingerprint,n,at,code,slot,identity)
        return JSONObject().put("project",project).put("device",r.device.toString()).put("nonce",ProjectLicenseProtocol.b64(n)).put("timestamp",at)
            .put("spki",ProjectLicenseProtocol.b64(store.publicKey(r))).put("signature",ProjectLicenseProtocol.b64(store.sign(r,proof))).also{if(code!=null)it.put("code",code);if(slot!=null)it.put("slot",slot);if(identity!=null)it.put("identity",identity.toString())}
    }
    private fun acceptBinding(r:EnrollmentRecord,response:JSONObject):ProjectBinding{
        check(exact(response,"binding"));val b=response.getJSONObject("binding")
        check(exact(b,"project","customer","license","device","fingerprint")&&b.getString("project")==project)
        val value=LicenseBinding(uuid(b.getString("customer")),uuid(b.getString("license")),uuid(b.getString("device")),b.getString("fingerprint"))
        store.bind(r,value);return binding(store.load())
    }
    fun activate(code:String):ProjectBinding=synchronized(lock){
        checkNotNull(foregroundGate.capture());lease=null;require(ProjectLicenseProtocol.validCode(code));val r=store.initialize();check(!r.pending&&r.binding==null)
        val n=ByteArray(32).also(random::nextBytes)
        try{val q=request(r,"activate",n,code);val pending=store.markPending(r);acceptBinding(pending,post("/v2/activate",q,201))}finally{n.fill(0)}
    }
    fun recover():ProjectBinding=synchronized(lock){
        checkNotNull(foregroundGate.capture());lease=null;val r=store.load();check(r.pending&&r.binding==null)
        val n=ByteArray(32).also(random::nextBytes)
        try{acceptBinding(r,post("/v2/recover",request(r,"recover",n),200))}finally{n.fill(0)}
    }
    fun refresh():Boolean=synchronized(lock){
        lease=null;leaseEpoch=null
        try{
            val epoch=checkNotNull(foregroundGate.capture())
            val r=store.load();val b=binding(r);val n=ByteArray(32).also(random::nextBytes)
            try{
                val q=request(r,"renew",n);val sent=SystemClock.elapsedRealtime();val response=post("/v2/renew",q,200);val received=SystemClock.elapsedRealtime()
                check(exact(response,"lease"));val next=checkNotNull(verifier.verify(response.getString("lease"),b,n,sent,received))
                check(foregroundGate.valid(epoch)&&next.sequence>highestSequence);highestSequence=next.sequence;leaseEpoch=epoch;lease=next;true
            }finally{n.fill(0)}
        }catch(_:Exception){false}
    }
    fun enrollmentPhase():EnrollmentPhase=synchronized(lock){
        val r=store.loadExisting()?:return@synchronized EnrollmentPhase.NEW
        when{r.pending->EnrollmentPhase.PENDING;r.binding!=null->EnrollmentPhase.BOUND;else->EnrollmentPhase.NEW}
    }
    fun currentLease():ProjectLease?=synchronized(lock){lease?.takeIf{leaseEpoch?.let(foregroundGate::valid)==true&&it.validAt(SystemClock.elapsedRealtime())}}
    /** Online check is required for each sensitive action; never authorize using list/cached lease alone. */
    fun slotAction(action:String,slot:String):JSONObject=synchronized(lock){
        try{
            val epoch=checkNotNull(foregroundGate.capture())
            check(action in setOf("allocate","check","release-request","list"))
            val r=store.load();val b=binding(r);val l=checkNotNull(currentLease());check(l.binding==b)
            val n=ByteArray(32).also(random::nextBytes)
            try{
                check(foregroundGate.valid(epoch));val q=request(r,"slot-"+action,n,slot=slot);val sent=SystemClock.elapsedRealtime();val out=post("/v2/slots/"+action,q,200)
                check(foregroundGate.valid(epoch)&&SystemClock.elapsedRealtime()-sent<=30_000L&&l.validAt(SystemClock.elapsedRealtime()))
                check(out.getString("project")==project&&out.getString("device")==b.device.toString())
                if(action=="check"){
                    check(exact(out,"project","device","slot","action","confirmed","revision","featureMask"))
                    check(out.getString("slot")==slot&&out.getString("action")==action&&out.getBoolean("confirmed"))
                    check(out.getLong("revision")==l.revision&&out.getInt("featureMask")==l.featureMask)
                }else if(action!="list")check(exact(out,"project","device","slot","action","confirmed")&&out.getString("slot")==slot&&out.getString("action")==action&&out.getBoolean("confirmed"))
                out
            }finally{n.fill(0)}
        }catch(e:Exception){lease=null;throw e}
    }
    /** Server list includes all devices; only expose local slots to the UI. */
    fun slotSnapshot():ProjectSlotSnapshot=synchronized(lock){
        try{
            val expected=checkNotNull(currentLease())
            val out=slotAction("list","-")
            check(currentLease()===expected)
            check(exact(out,"project","device","limit","used","available","slots"))
            val rows=out.getJSONArray("slots")
            check(rows.length()<=30)
            val items=(0 until rows.length()).map{index->
                val row=rows.getJSONObject(index)
                check(exact(row,"slot_id","device_id","state"))
                ProjectSlotRow(row.getString("slot_id"),row.getString("device_id"),row.getString("state"))
            }
            ProjectSlotSnapshot.validate(expected.binding.device.toString(),expected.limit,
                out.get("limit") as Int,out.get("used") as Int,out.get("available") as Int,items)
        }catch(e:Exception){invalidate();throw e}
    }
    /** Local eligibility only; owner must still verify cleanup before final release. */
    fun requestSlotRetirement(slot:UUID,logoutObserved:Boolean):Boolean=synchronized(lock){
        try{
            check(refresh())
            val l=checkNotNull(currentLease())
            val v=NativeVault(appContext,AccountScope(l.binding.customer,l.binding.license,slot),project)
            check(logoutObserved||v.neverInitialized())
            slotAction("release-request",slot.toString());true
        }catch(_:Exception){lease=null;false}
    }
    /** Fresh online admission before opening a project-scoped native vault. */
    fun admitNativeSlot(slot:UUID):NativeVault?=synchronized(lock){
        try{
            val epoch=checkNotNull(foregroundGate.capture());check(refresh()&&foregroundGate.valid(epoch))
            val l=checkNotNull(currentLease());slotAction("check",slot.toString());check(foregroundGate.valid(epoch)&&currentLease()===l)
            NativeVault(appContext,AccountScope(l.binding.customer,l.binding.license,slot),project)
        }catch(_:Exception){lease=null;null}
    }
    private fun identityAction(action:String,slot:UUID,providerId:Long):Boolean{
        val epoch=checkNotNull(foregroundGate.capture());val l=checkNotNull(currentLease());val r=store.load()
        check(l.binding==binding(r)&&providerId>0&&action in setOf("bind","check"))
        val n=ByteArray(32).also(random::nextBytes)
        try{
            val q=request(r,"identity-"+action,n,slot=slot.toString(),identity=providerId)
            val sent=SystemClock.elapsedRealtime();val out=post("/v2/identity/"+action,q,200)
            return foregroundGate.valid(epoch)&&SystemClock.elapsedRealtime()-sent<=30_000L&&currentLease()===l&&
                exact(out,"project","device","slot","action","confirmed","revision","featureMask")&&out.getString("project")==project&&out.getString("device")==l.binding.device.toString()&&out.getString("slot")==slot.toString()&&out.getString("action")==action&&out.getBoolean("confirmed")&&out.getLong("revision")==l.revision&&out.getInt("featureMask")==l.featureMask
        }finally{n.fill(0)}
    }
    /** Call only with identity from successful provider GetMe, never typed input. */
    fun bindNativeIdentity(slot:UUID,providerId:Long):Boolean=synchronized(lock){
        try{
            val epoch=checkNotNull(foregroundGate.capture());check(refresh()&&foregroundGate.valid(epoch))
            val l=checkNotNull(currentLease());val v=NativeVault(appContext,AccountScope(l.binding.customer,l.binding.license,slot),project)
            val old=v.boundId();check(old==null||old==providerId);check(identityAction("bind",slot,providerId))
            v.bind(providerId);check(foregroundGate.valid(epoch)&&currentLease()===l);true
        }catch(_:Exception){lease=null;false}
    }
    /** Recheck bound provider identity without granting any posting feature. */
    fun checkNativeIdentity(slot:UUID,providerId:Long):Boolean=synchronized(lock){
        try{
            val epoch=checkNotNull(foregroundGate.capture());check(refresh()&&foregroundGate.valid(epoch))
            val l=checkNotNull(currentLease());val v=NativeVault(appContext,AccountScope(l.binding.customer,l.binding.license,slot),project)
            check(v.boundId()==providerId&&identityAction("check",slot,providerId));check(foregroundGate.valid(epoch)&&currentLease()===l);true
        }catch(_:Exception){lease=null;false}
    }
    /** IO-thread authorization primitive for future native integration.
     * Fresh signed lease + current slot revision/mask; no cached-only grant.
     * Must be called immediately before action; cannot cancel already accepted work. */
    fun authorizeOperation(slot:UUID,providerId:Long,operation:CommercialOperation):Boolean=synchronized(lock){
        try{
            val epoch=checkNotNull(foregroundGate.capture())
            check(refresh()&&foregroundGate.valid(epoch))
            val current=checkNotNull(currentLease())
            check(CommercialOperationRules.allows(current.featureMask,operation))
            val v=NativeVault(appContext,AccountScope(current.binding.customer,current.binding.license,slot),project)
            check(v.boundId()==providerId&&identityAction("check",slot,providerId))
            check(foregroundGate.valid(epoch)&&currentLease()===current&&current.validAt(SystemClock.elapsedRealtime()))
            true
        }catch(_:Exception){lease=null;false}
    }
    /** Entitlement check for a local, non-sending review reminder. */
    fun authorizeReview(slot:UUID,providerId:Long,weekly:Boolean):Boolean=synchronized(lock){
        if(!checkNativeIdentity(slot,providerId))return@synchronized false
        val current=currentLease()?:return@synchronized false
        FeaturePolicy.allows(current.featureMask,if(weekly)PostingFeature.WEEKLY else PostingFeature.DAILY)
    }
    fun invalidate()=synchronized(lock){lease=null;leaseEpoch=null}
    companion object{private val lock=Any()}
}
