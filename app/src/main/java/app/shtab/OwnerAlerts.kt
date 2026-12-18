package app.shtab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class OwnerAlerts(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        private const val CHANNEL = "owner"

        fun schedule(context: Context) {
            val work = PeriodicWorkRequestBuilder<OwnerAlerts>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                CHANNEL, ExistingPeriodicWorkPolicy.KEEP, work,
            )
        }
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return Result.retry()
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, "Події Штабу", NotificationManager.IMPORTANCE_DEFAULT,
        ))
        val prefs = ctx.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val digest = MessageDigest.getInstance("SHA-256")

        suspend fun checkSource(id: Int, title: String, fetch: suspend () -> List<String>) {
            try {
                val keys = fetch().map {
                    android.util.Base64.encodeToString(digest.digest(it.toByteArray()), android.util.Base64.NO_WRAP)
                }.toSet()
                val previous = prefs.getStringSet(id.toString(), null)
                if (previous != null && keys.any { it !in previous } && manager.areNotificationsEnabled()) {
                    val alert = Notification.Builder(ctx, CHANNEL)
                        .setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("Штаб").setContentText(title)
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setContentIntent(open).setAutoCancel(true).build()
                    manager.notify(id, alert)
                }
                prefs.edit().putStringSet(id.toString(), keys).apply()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the previous snapshot when this service is unavailable.
            }
        }

        val hub = Hub(ctx)
        if (hub.token.isNotBlank()) {
            checkSource(1, "Нове повідомлення для власника") {
                hub.chat().filter { it.to == "Власник" }.map { it.id.ifBlank { it.time + it.text } }
            }
            checkSource(2, "Задача потребує участі власника") {
                hub.tasks().filter { it.status == "Потрібен власник" }.map { it.id }
            }
        }
        val bridge = Bridge(ctx)
        if (bridge.code.isNotBlank()) {
            checkSource(3, "ШІ отримав відмову в доступі") {
                bridge.log().filter { line ->
                    val reason = line.substringAfter("→ ERROR ", "")
                    listOf("outside allowed", "blocked", "allowed only", "access is off",
                        "belongs to", "Permission denied", "limit reached", "unknown tool")
                        .any { reason.contains(it, ignoreCase = true) }
                }
            }
            checkSource(4, "Є новий запит на підтвердження") { bridge.pendingIds() }
            // нові звернення ШІ і ті, у яких закінчився час «відкласти»
            checkSource(5, "ШІ чекає твого рішення у «Від мене»") { bridge.openAskIds() }
        }
        return Result.success()
    }
}
