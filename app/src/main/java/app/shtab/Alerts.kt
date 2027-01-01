package app.shtab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Одна новина для власника. [key] — щоб не сповіщати двічі; [answers] — кнопки прямо в сповіщенні. */
data class Alert(
    val key: String, val title: String, val text: String, val tab: Tab, val task: String = "",
    val askId: String = "", val answers: List<String> = emptyList(),
)

/** Що нового порівняно з минулим разом. Перший запуск нічого не показує: старе — не новина. */
fun newAlerts(previous: Set<String>?, now: List<Alert>): List<Alert> =
    if (previous == null) emptyList() else now.filter { it.key !in previous }

object Alerts {
    const val TAB = "app.shtab.TAB"
    const val TASK = "app.shtab.TASK"
    const val WORK = "owner"
    private const val NOW = "owner-now"
    private const val SOON = "owner-soon"

    /** Окремі категорії: «Готові задачі» можна заглушити, не втративши «Рішень». */
    enum class Kind(val id: String, val label: String, val importance: Int) {
        DECISION("decisions", "Потрібне твоє рішення", NotificationManager.IMPORTANCE_HIGH),
        MESSAGE("messages", "Повідомлення від ШІ", NotificationManager.IMPORTANCE_DEFAULT),
        RESULT("results", "Готові задачі", NotificationManager.IMPORTANCE_LOW),
        SAFETY("safety", "Безпека", NotificationManager.IMPORTANCE_DEFAULT),
    }

    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<OwnerAlerts>(15, TimeUnit.MINUTES).build(),
        )
    }

    /** Перевірити зараз: Termux сказав, що є нове. [soon] — щойно вже перевіряли, тож ще раз за кілька секунд. */
    fun checkNow(context: Context, soon: Boolean) {
        val work = OneTimeWorkRequestBuilder<OwnerAlerts>()
        if (soon) work.setInitialDelay(5, TimeUnit.SECONDS)
        else if (Build.VERSION.SDK_INT >= 31) work.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        WorkManager.getInstance(context).enqueueUniqueWork(
            if (soon) SOON else NOW, if (soon) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE, work.build())
    }

    fun channels(context: Context): NotificationManager? {
        val m = context.getSystemService(NotificationManager::class.java) ?: return null
        m.deleteNotificationChannel("owner")   // стара спільна категорія
        Kind.entries.forEach { m.createNotificationChannel(NotificationChannel(it.id, it.label, it.importance)) }
        return m
    }

    fun post(context: Context, m: NotificationManager, kind: Kind, a: Alert, gone: Long = 0) {
        val open = PendingIntent.getActivity(
            context, a.key.hashCode(),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setAction("open." + a.key).putExtra(TAB, a.tab.name).putExtra(TASK, a.task),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, kind.id).setSmallIcon(R.drawable.ic_done)
            .setContentTitle(a.title).setContentText(a.text).setStyle(Notification.BigTextStyle().bigText(a.text))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).setTimeoutAfter(gone)
        a.answers.forEachIndexed { i, answer ->
            val tap = PendingIntent.getBroadcast(
                context, (a.key + i).hashCode(),
                Intent(context, AnswerReceiver::class.java).setAction("answer." + a.key + i)
                    .putExtra("ask", a.askId).putExtra("answer", answer).putExtra("key", a.key),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            n.addAction(Notification.Action.Builder(null as Icon?, answer, tap)
                .apply { if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true) }.build())
        }
        m.notify(kind.id, a.key.hashCode(), n.build())
    }
}

/** Termux (міст або демон) просить перевірити нове. Вмісту не приймає: додаток сам питає міст і хаб. */
class PokeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val now = SystemClock.elapsedRealtime()
        val soon = last > 0 && now - last < 5000    // частий сигнал (чи чужий додаток) не змусить перевіряти безперервно
        if (!soon) last = now
        Alerts.checkNow(context.applicationContext, soon)
    }
    private companion object { @Volatile var last = 0L }
}

/** Кнопка відповіді в сповіщенні. Лише для питань ШІ: захищені дії дозволяються тільки в самому «Штабі». */
class AnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ask = intent.getStringExtra("ask") ?: return
        val answer = intent.getStringExtra("answer") ?: return
        val key = intent.getStringExtra("key") ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val why = trouble { Bridge(context).answerAsk(ask, answer) }
                val m = Alerts.channels(context) ?: return@launch
                m.cancel(Alerts.Kind.DECISION.id, key.hashCode())
                if (why == null) Alerts.post(context, m, Alerts.Kind.RESULT, Alert("$key+", "Відповідь передано", "«$answer»", Tab.INBOX), 4000)
                else Alerts.post(context, m, Alerts.Kind.DECISION,
                    Alert("$key!", "Відповідь не передано", "«$answer»: $why Відкрий «Від мене» і спробуй там.", Tab.INBOX))
            } finally { pending.finish() }
        }
    }
}

class OwnerAlerts(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val m = Alerts.channels(ctx) ?: return Result.retry()
        val prefs = ctx.getSharedPreferences("alerts", Context.MODE_PRIVATE)

        /** Кожне джерело — окремо: якщо міст мовчить, новини хаба все одно приходять. */
        suspend fun check(kind: Alerts.Kind, source: String, fetch: suspend () -> List<Alert>) {
            val found = ArrayList<Alert>()
            if (trouble { found += fetch() } != null) return   // немає зв'язку — попередній знімок лишається
            val previous = prefs.getStringSet(source, null)
            val keys = found.map { it.key }.toSet()
            val news = newAlerts(previous, found)
            if (news.isNotEmpty() && m.areNotificationsEnabled() && !MainActivity.visible) {
                if (news.size <= 4) news.forEach { Alerts.post(ctx, m, kind, it) }
                else Alerts.post(ctx, m, kind, Alert(source, kind.label, "Нових: ${news.size}. " + news.take(4).joinToString("; ") { it.title }, news[0].tab))
            }
            previous.orEmpty().filter { it !in keys }.forEach { m.cancel(kind.id, it.hashCode()) }   // вже вирішено деінде
            prefs.edit().putStringSet(source, keys).apply()
        }

        val hub = Hub(ctx)
        if (hub.token.isNotBlank()) {
            var tasks: List<Task>? = null
            trouble { tasks = hub.tasks(hub.tasksJson(fresh = true)) }
            tasks?.let { all ->
                check(Alerts.Kind.DECISION, "tasks") { all.filter { it.status == NEEDS_OWNER }.map {
                    Alert(it.id, "Потрібен ти: ${it.title}", journal(it.result).lastOrNull()?.text?.take(300) ?: "Відкрий задачу", Tab.INBOX, it.id)
                } }
                val seen = Seen(ctx).apply { sync(all) }
                check(Alerts.Kind.RESULT, "done") { seen.fresh(all).map {
                    Alert(it.id, "Готово: ${it.title}", it.executor + ". " + (journal(it.result).lastOrNull()?.text?.take(300) ?: ""), Tab.TASKS, it.id)
                } }
            }
            check(Alerts.Kind.DECISION, "plans") { hub.plans().map {
                Alert("plan-${it.id}", "План Pocket AGI чекає рішення", it.goal.take(200) + it.steps.joinToString("") { s -> "\n$s" }.take(300), Tab.INBOX)
            } }
            check(Alerts.Kind.MESSAGE, "chat") { hub.chat(hub.chatJson(fresh = true)).filter { it.to == "Власник" && !it.text.startsWith("📝") }.map {
                Alert(it.id, it.author, it.text.take(300), Tab.CHAT)
            } }
            check(Alerts.Kind.MESSAGE, "rooms") { hub.rooms().filter { it.mine && it.room != BOARD && it.unread > 0 }.map {
                Alert("${it.room}:${it.at}", roomTitle(it.room), it.last.take(300), Tab.CHAT)
            } }
        }
        val bridge = Bridge(ctx)
        if (bridge.code.isNotBlank()) {
            check(Alerts.Kind.DECISION, "asks") { bridge.inbox().first.filter { it.status == "open" }.map {
                Alert(it.id, "${it.author} питає" + (if (it.title.isBlank()) "" else ": ${it.title}"), it.question.take(400), Tab.INBOX,
                    askId = it.id, answers = it.options.takeIf { o -> o.size <= 3 }.orEmpty())
            } }
            check(Alerts.Kind.DECISION, "approvals") { bridge.approvals().map {
                Alert(it.optString("id"), "${it.optString("agent")} просить дозвіл", toolLabel(it.optString("tool")) + ". " +
                    it.optJSONObject("arguments")?.optString("title").orEmpty(), Tab.INBOX)
            } }
            check(Alerts.Kind.SAFETY, "denied") { bridge.log().filter { line ->
                val reason = line.substringAfter("→ ERROR ", "")
                listOf("outside allowed", "blocked", "allowed only", "access is off", "belongs to", "Permission denied", "limit reached", "unknown tool")
                    .any { reason.contains(it, ignoreCase = true) }
            }.map { Alert(it, "ШІ отримав відмову в доступі", it.removePrefix("- ").replace("**", "").take(300), Tab.ACCESS) } }
        }
        return Result.success()
    }
}
