package com.mango.messenger

import com.mango.core.security.LocalStorageCipher

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import androidx.work.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One encrypted, bounded crash report. No exception messages or account data in its body. */
internal object AutoDiagnostics {
    private fun prefs(c:Context)=c.getSharedPreferences("auto-diagnostics",Context.MODE_PRIVATE)
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"auto-diagnostic.enc"))
    private val binding="mango:auto-diagnostic:v1".toByteArray()
    private fun cipher()=LocalStorageCipher("mango_auto_diagnostic_v1")
    fun enabled(c:Context)=prefs(c).getBoolean("enabled",true)
    fun enable(c:Context,value:Boolean){prefs(c).edit().putBoolean("enabled",value).commit();if(value)schedule(c)else{clear(c);WorkManager.getInstance(c).cancelUniqueWork("auto-diagnostics-now");WorkManager.getInstance(c).cancelUniqueWork("auto-diagnostics-periodic")}}
    @Synchronized fun clear(c:Context){file(c).delete()}
    fun lastSent(c:Context)=prefs(c).getLong("sent_at",0)
    fun owner(c:Context,value:String){prefs(c).edit().putString("owner",value).apply()}
    @Synchronized fun pending(c:Context):JSONObject? = runCatching {
        val f=file(c);if(!f.baseFile.exists())return@runCatching null
        if(f.baseFile.length()>12000){f.delete();return@runCatching null}
        val p=JSONObject(String(cipher().decrypt(f.readFully(),binding)))
        if(System.currentTimeMillis()-p.getLong("at")>TimeUnit.DAYS.toMillis(7)){f.delete();null}else p
    }.getOrElse{clear(c);null}
    @Synchronized fun capture(c:Context,error:Throwable){
        if(!enabled(c)||pending(c)!=null||System.currentTimeMillis()-lastSent(c)<TimeUnit.DAYS.toMillis(1))return
        val p=JSONObject().put("id",UUID.randomUUID().toString()).put("at",System.currentTimeMillis()).put("owner",prefs(c).getString("owner",""))
            .put("body","Mango Messenger Android ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\nAndroid API: ${Build.VERSION.SDK_INT}\n"+DiagnosticText.crash(error))
        val f=file(c);val output=f.startWrite();try{output.write(cipher().encrypt(p.toString().toByteArray(),binding));f.finishWrite(output)}catch(e:Throwable){f.failWrite(output);throw e}
    }
    @Synchronized fun sent(c:Context,id:String){if(pending(c)?.optString("id")==id)clear(c);prefs(c).edit().putLong("sent_at",System.currentTimeMillis()).putString("sent_id",id).commit()}
    fun schedule(c:Context){if(!enabled(c))return;val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();val manager=WorkManager.getInstance(c)
        manager.enqueueUniquePeriodicWork("auto-diagnostics-periodic",ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<AutoDiagnosticsWorker>(15,TimeUnit.MINUTES).setConstraints(constraints).build())
        manager.enqueueUniqueWork("auto-diagnostics-now",ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<AutoDiagnosticsWorker>().setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
    }
}

@androidx.hilt.work.HiltWorker
class AutoDiagnosticsWorker @dagger.assisted.AssistedInject constructor(
 @dagger.assisted.Assisted c:Context,@dagger.assisted.Assisted p:WorkerParameters,
 private val guard:com.mango.core.data.session.AccountGuard,
 private val remote:com.mango.core.network.AccountFeaturesRemote
):CoroutineWorker(c,p){
 override suspend fun doWork():Result {
  val c=applicationContext;if(!AutoDiagnostics.enabled(c))return Result.success()
  return try{guard.withVerifiedOwner { owner ->
   AutoDiagnostics.owner(c,owner)
   val report=AutoDiagnostics.pending(c)?:return@withVerifiedOwner Result.success()
   if(report.optString("owner").let{it.isNotEmpty()&&it!=owner}){AutoDiagnostics.clear(c);return@withVerifiedOwner Result.success()}
   if(!AutoDiagnostics.enabled(c))return@withVerifiedOwner Result.success()
   val id=report.getString("id")
   when(remote.createSupport(com.mango.core.network.SupportCreateDto(id,"Автодиагностика Android",report.getString("body")))){
    is com.mango.core.common.Outcome.Success->{AutoDiagnostics.sent(c,id);Result.success()}
    is com.mango.core.common.Outcome.Failure->Result.retry()
   }
  }?:Result.success()}catch(e:CancellationException){throw e}catch(_:Exception){Result.retry()}
 }
}
