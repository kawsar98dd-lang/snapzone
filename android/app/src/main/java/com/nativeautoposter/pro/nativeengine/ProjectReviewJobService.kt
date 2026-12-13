package com.nativeautoposter.pro.nativeengine

import android.Manifest
import android.app.*
import android.app.job.*
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import com.nativeautoposter.pro.BuildConfig
import java.time.*
import java.util.UUID
import kotlinx.coroutines.*

/** No Telegram sessions, posting content, or network in the job. A local reminder
 * may remain after remote revocation until cancelled or its 30-day expiry. */
internal object ProjectReviewJobs {
    const val ID=0x545052
    private const val CHANNEL="project_review_v1"
    private const val PREFS="project_review_receipts_v1"
    private fun scheduler(c:Context)=checkNotNull(c.getSystemService(JobScheduler::class.java))
    private fun manager(c:Context)=checkNotNull(c.getSystemService(NotificationManager::class.java))
    private fun valid(c:Context)=BuildConfig.PROJECT_LICENSE_V2&&CommercialCandidateConfig.isCandidate(c)&&ProjectCandidateMode.selected(c)
    fun canNotify(c:Context)=(Build.VERSION.SDK_INT<33||c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)&&manager(c).areNotificationsEnabled()&&manager(c).getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
    fun armed(c:Context)=runCatching{scheduler(c).getPendingJob(ID)!=null}.getOrDefault(false)
    fun cancel(c:Context):Boolean=runCatching{scheduler(c).cancel(ID);manager(c).cancel(ID);scheduler(c).getPendingJob(ID)==null}.getOrDefault(false)
    fun arm(c:Context,p:ProjectReviewPlan,bn:Boolean):Boolean=runCatching{
        check(valid(c)&&canNotify(c)&&scheduler(c).getPendingJob(ID)==null&&ProjectReviewRules.next(p,System.currentTimeMillis()/1000)!=null)
        val e=PersistableBundle().apply{putString("project",BuildConfig.TGP_PROJECT_ID);putString("token",UUID.randomUUID().toString());putString("time",p.time.toString());putInt("weekday",p.weekday?.value?:0);putString("zone",p.zone.id);putLong("start",p.start);putLong("end",p.end);putBoolean("bn",bn)}
        scheduler(c).schedule(JobInfo.Builder(ID,ComponentName(c,ProjectReviewJobService::class.java)).setExtras(e).setPeriodic(3600000L).setPersisted(true).build())==JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)
    fun cancelMatching(c:Context,token:String?){
        if(token!=null&&scheduler(c).getPendingJob(ID)?.extras?.getString("token")==token)cancel(c)
    }
    @android.annotation.SuppressLint("MissingPermission")
    fun run(c:Context,e:PersistableBundle){
        val token=checkNotNull(e.getString("token"))
        check(valid(c)&&e.getString("project")==BuildConfig.TGP_PROJECT_ID&&UUID.fromString(token).toString()==token)
        if(scheduler(c).getPendingJob(ID)?.extras?.getString("token")!=token)return
        val p=ProjectReviewPlan(checkNotNull(ProjectReviewRules.parseTime(checkNotNull(e.getString("time")))),e.getInt("weekday").let{if(it==0)null else DayOfWeek.of(it)},ZoneId.of(checkNotNull(e.getString("zone"))),e.getLong("start"),e.getLong("end"))
        val now=System.currentTimeMillis()/1000
        if(!canNotify(c)||now>=p.end){cancelMatching(c,token);return}
        val prefs=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        val last=if(prefs.getString("token",null)==token)prefs.getLong("at",0)else 0
        val due=ProjectReviewRules.due(p,now,last)?:return
        val launch=c.packageManager.getLaunchIntentForPackage(c.packageName)?:return
        if(!prefs.edit().putString("token",token).putLong("at",due).commit())return
        if(scheduler(c).getPendingJob(ID)?.extras?.getString("token")!=token)return
        val nm=manager(c);nm.createNotificationChannel(NotificationChannel(CHANNEL,"Project review",NotificationManager.IMPORTANCE_DEFAULT))
        val intent=PendingIntent.getActivity(c,ID,launch,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(ID,Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TGPostOne").setContentText(if(e.getBoolean("bn"))"পরিকল্পনা পর্যালোচনা করুন। কোনো পোস্ট পাঠানো হয়নি।" else "Review your plan. No post has been sent.").setContentIntent(intent).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build())
    }
}
class ProjectReviewJobService:JobService(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var active:JobParameters?=null
    private var task:Job?=null
    override fun onStartJob(params:JobParameters):Boolean{
        if(params.jobId!=ProjectReviewJobs.ID||active!=null)return false
        active=params
        task=scope.launch{
            try{withContext(Dispatchers.IO){ProjectReviewJobs.run(this@ProjectReviewJobService,params.extras)}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){runCatching{ProjectReviewJobs.cancelMatching(this@ProjectReviewJobService,params.extras.getString("token"))}}
            finally{if(active===params){active=null;task=null;jobFinished(params,false)}}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        if(active===params){active=null;task?.cancel();task=null}
        return false
    }
    override fun onDestroy(){active=null;scope.cancel();super.onDestroy()}
}
