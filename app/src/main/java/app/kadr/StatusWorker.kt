package app.kadr

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object StatusSync {
    const val JOB="kadr-ticket-sync"
    const val OPEN="app.kadr.OPEN_EPISODE"
    val changes=MutableSharedFlow<Unit>(extraBufferCapacity=1)
    val lock=Mutex()

    fun schedule(c:Context,active:Boolean) {
        val pool=WorkManager.getInstance(c)
        if(active) pool.enqueueUniquePeriodicWork(JOB,ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<StatusWorker>(15,TimeUnit.MINUTES).build())
        else pool.cancelUniqueWork(JOB)
    }

    private fun notify(c:Context,t:Ticket,title:String) {
        if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(c,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return
        val nm=c.getSystemService(NotificationManager::class.java) ?: return
        if(!nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(NotificationChannel(JOB,"Відповіді Штабу",NotificationManager.IMPORTANCE_DEFAULT))
        val open=Intent(c,app.shtab.MainActivity::class.java).apply {
            action=OPEN
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("episode",t.episodeId)
        }
        val tap=PendingIntent.getActivity(c,t.id.hashCode(),open,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n=NotificationCompat.Builder(c,JOB).setSmallIcon(app.shtab.R.drawable.ic_done)
            .setContentTitle("Готово · ${t.type.label}").setContentText(title).setContentIntent(tap)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).build()
        nm.notify(t.id,1,n)
    }

    // Only GETs are scheduled. Even after a process restart a POST requires an explicit user action.
    suspend fun poll(c:Context,db:StudioDb,hub:Hub,enabled:()->Boolean={true}):Int=lock.withLock {
        val snapshot=db.snapshot()
        val titles=snapshot.episodes.associate { it.id to it.title }
        var n=0
        for(t in snapshot.tickets.filter { it.needsUpdate }.sortedBy { it.updated }.take(50)) {
            currentCoroutineContext().ensureActive()
            if(!enabled()) break
            val fresh=try { hub.refresh(t) } catch(e:ExpiredCode) {throw e}
                catch(e:IllegalStateException) {
                    if(e.message?.endsWith("404")==true) t.copy(status="Видалено") else throw e
                }
            if(!enabled()) break
            try { db.saveTicket(fresh,false) } catch(_:IllegalStateException) {continue}
            if(t.status!=fresh.status || t.result!=fresh.result) {
                n++
                if((fresh.result.isNotBlank() && t.result.isBlank()) ||
                    (fresh.status.lowercase() in listOf("готово","done","виконано") && t.result.isBlank()))
                    runCatching { notify(c,fresh,titles[t.episodeId].orEmpty()) }
                changes.tryEmit(Unit)
            }
        }
        n
    }
}
class StatusWorker(c:Context,params:WorkerParameters):CoroutineWorker(c,params) {
    internal var clientProvider:()->Hub?={
        PairVault(applicationContext).load()?.let { Hub(it.code,it.legacy) }
    }
    override suspend fun doWork():Result=withContext(Dispatchers.IO) {
        try {
            val client=clientProvider() ?: return@withContext Result.success()
            if(!client.ping()) return@withContext Result.success()
            StudioDb(applicationContext).use { db ->
                StatusSync.poll(applicationContext,db,client) { !isStopped }
            }
            Result.success()
        } catch(e:CancellationException) {throw e}
        catch(_:ExpiredCode) {Result.failure()}
        catch(_:Exception) { if(runAttemptCount<2) Result.retry() else Result.failure() }
    }
}
