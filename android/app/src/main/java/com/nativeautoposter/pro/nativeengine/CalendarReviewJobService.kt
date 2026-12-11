package com.nativeautoposter.pro.nativeengine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import kotlinx.coroutines.*
import java.util.UUID

/** Inexact, OS-managed local reminders only. One explicitly armed plan per app.
 * No Telegram client, credentials, content, network, or automatic send. */
internal object CalendarReviewJobs{
    const val JOB_ID=0x485952
    const val CHANNEL="calendar_review"
    private const val PREFS="calendar_review_v1"
    internal fun scheduler(c:Context)=c.getSystemService(JobScheduler::class.java)
    internal fun manager(c:Context)=c.getSystemService(NotificationManager::class.java)
    fun canNotify(c:Context):Boolean =
        (Build.VERSION.SDK_INT<33||c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)&&
        manager(c).areNotificationsEnabled()
    internal fun token(draft:HybridDraft)=draft.plan.id.toString()+":"+draft.plan.revision
    private fun extras(draft:HybridDraft,bn:Boolean)=PersistableBundle().apply{
        val p=draft.plan
        putString("customer",p.scope.customer.toString());putString("license",p.scope.license.toString());putString("slot",p.scope.slot.toString())
        putLong("account",p.accountId);putString("token",token(draft));putBoolean("bn",bn)
    }
    fun arm(c:Context,draft:HybridDraft,bn:Boolean):Boolean = runCatching{
        check(CommercialCandidateConfig.isCandidate(c)&&canNotify(c)&&draft.state==HybridDraftState.DRAFT&&draft.plan.startAt>1L)
        check(HybridSchedulerRules.nextCalendarDate(draft.plan,System.currentTimeMillis()/1000L)!=null)
        val info=JobInfo.Builder(JOB_ID,ComponentName(c,CalendarReviewJobService::class.java))
            .setExtras(extras(draft,bn)).setPeriodic(3600000L).setPersisted(true).build()
        scheduler(c).schedule(info)==JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)
    fun cancelMatching(c:Context,draft:HybridDraft){
        runCatching{if(current(c,token(draft))){scheduler(c).cancel(JOB_ID);manager(c).cancel(JOB_ID)}}
    }
    internal fun current(c:Context,token:String)=scheduler(c).getPendingJob(JOB_ID)?.extras?.getString("token")==token
    internal fun read(c:Context,e:PersistableBundle):HybridDraft?{
        val scope=AccountScope(UUID.fromString(checkNotNull(e.getString("customer"))),UUID.fromString(checkNotNull(e.getString("license"))),UUID.fromString(checkNotNull(e.getString("slot"))))
        val d=HybridDraftStore(c,scope,e.getLong("account")).load()?:return null
        return d.takeIf{token(it)==e.getString("token")&&it.state==HybridDraftState.DRAFT&&it.plan.startAt>1L}
    }
    internal fun last(c:Context,token:String):Long{
        val p=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        return if(p.getString("token",null)==token)p.getLong("occurrence",0)else 0
    }
    // Record before notifying. A crash can omit a reminder, never duplicate a post.
    internal fun mark(c:Context,token:String,at:Long)=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        .edit().putString("token",token).putLong("occurrence",at).commit()
    @SuppressLint("MissingPermission")
    internal fun notifyReview(c:Context,bn:Boolean){
        if(!canNotify(c))return
        val nm=manager(c)
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"Calendar review",NotificationManager.IMPORTANCE_DEFAULT))
        val launch=c.packageManager.getLaunchIntentForPackage(c.packageName)?:return
        val intent=PendingIntent.getActivity(c,JOB_ID,launch,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification=Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("TGPostOne").setContentText(if(bn)"পরবর্তী পরিকল্পনা পর্যালোচনা করুন। কোনো পোস্ট পাঠানো হয়নি।" else "Review your next plan. No post has been sent.")
            .setContentIntent(intent).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build()
        nm.notify(JOB_ID,notification)
    }
}
class CalendarReviewJobService:JobService(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var active:JobParameters?=null
    private var running:Job?=null
    override fun onStartJob(params:JobParameters):Boolean{
        if(params.jobId!=CalendarReviewJobs.JOB_ID||!CommercialCandidateConfig.isCandidate(this)||active!=null)return false
        active=params
        running=scope.launch{
            var stop=false
            try{
                val token=checkNotNull(params.extras.getString("token"))
                val draft=withContext(Dispatchers.IO){CalendarReviewJobs.read(this@CalendarReviewJobService,params.extras)}
                val now=System.currentTimeMillis()/1000L
                if(draft==null||now>=draft.plan.endAt||!CalendarReviewJobs.canNotify(this@CalendarReviewJobService))stop=true
                else{
                    val at=withContext(Dispatchers.IO){
                        val due=CalendarReviewRules.due(draft,now,CalendarReviewJobs.last(this@CalendarReviewJobService,token))
                        if(due!=null&&CalendarReviewJobs.mark(this@CalendarReviewJobService,token,due))due else null
                    }
                    if(at!=null&&active===params&&CalendarReviewJobs.current(this@CalendarReviewJobService,token)){
                        CalendarReviewJobs.notifyReview(this@CalendarReviewJobService,params.extras.getBoolean("bn"))
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){stop=true}
            finally{
                if(active===params){
                    active=null;running=null
                    jobFinished(params,false)
                    val token=params.extras.getString("token")
                    if(stop&&token!=null&&CalendarReviewJobs.current(this@CalendarReviewJobService,token))
                        CalendarReviewJobs.scheduler(this@CalendarReviewJobService).cancel(params.jobId)
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        if(active===params){active=null;running?.cancel();running=null}
        return false
    }
    override fun onDestroy(){active=null;scope.cancel();super.onDestroy()}
}
