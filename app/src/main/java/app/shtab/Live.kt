package app.shtab

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Спільні дані екранів. Раніше кожен екран мав власний нескінченний опит (і навіть у фоні);
 * тепер один: лише поки «Штаб» на екрані, частіше — те, що зараз видно.
 * Останні задачі й розмова зберігаються, тож після запуску видно їх одразу, а не порожній екран.
 */
class Live(val hub: Hub, val bridge: Bridge, private val dir: File) {
    enum class Part { TASKS, CHAT, TEAM, ROOMS, PLANS, INBOX, ACCESS }

    var tasks by mutableStateOf<List<Task>?>(null)
        private set
    var chat by mutableStateOf<List<ChatMessage>?>(null)
        private set
    var team by mutableStateOf<TeamState?>(null)
    var rooms by mutableStateOf<List<MsgRoom>>(emptyList())
        private set
    var plans by mutableStateOf<List<Plan>>(emptyList())
        private set
    var asks by mutableStateOf<List<OwnerAsk>>(emptyList())
        private set
    var approvals by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    var agents by mutableStateOf<List<AiAgent>>(emptyList())
        private set
    /** Свіжість задач: без зв'язку показуємо останні відомі й чесно кажемо, на який час. */
    var net by mutableStateOf(Net())
        private set
    val errors = mutableStateMapOf<Part, String>()
    private val busy = mutableStateMapOf<Part, Boolean>()
    private val last = HashMap<Part, Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    val openAsks get() = asks.filter { it.status == "open" }
    /** Якщо ШІ вже поставив питання про цю задачу, показуємо питання, а не те саме двічі. */
    val ownerTasks get() = openAsks.mapNotNull { a -> a.taskId.filter(Char::isDigit).ifEmpty { null } }.toSet().let { asked ->
        tasks.orEmpty().filter { it.status == NEEDS_OWNER && it.code.filter(Char::isDigit) !in asked }
    }
    /** Скільки рішень чекають саме власника: число на «Від мене». */
    val waiting get() = openAsks.size + approvals.size + ownerTasks.size + plans.size
    val unread get() = rooms.filter { it.mine }.sumOf { it.unread }
    fun error(vararg p: Part): String? =
        if (hub.token.isBlank() && p.any { it != Part.INBOX && it != Part.ACCESS }) NOT_PAIRED else p.firstNotNullOfOrNull { errors[it] }

    init {
        runCatching {
            tasks = hub.tasks(JSONObject(File(dir, "tasks.json").readText()).also { net = Net(false, hub.net(it).at) })
            chat = hub.chat(JSONObject(File(dir, "chat.json").readText()))
        }
    }

    /** Як часто потрібна ця частина, поки відкрито вкладку, секунд. Notion за кешем хаба: 15 с задачі, 6 с розмова. */
    private fun period(p: Part, tab: Tab): Int = when (p) {
        Part.TASKS -> if (tab in setOf(Tab.TEAM, Tab.TASKS, Tab.INBOX)) 20 else 60
        Part.CHAT -> if (tab == Tab.CHAT) 6 else if (tab == Tab.TEAM) 20 else 60
        Part.TEAM -> if (tab == Tab.TEAM || tab == Tab.CHAT) 15 else 60
        Part.ROOMS -> if (tab == Tab.CHAT) 6 else 30
        Part.PLANS -> if (tab == Tab.INBOX || tab == Tab.AGI) 10 else 30
        Part.INBOX -> if (tab == Tab.INBOX) 5 else 20
        Part.ACCESS -> if (tab == Tab.TEAM || tab == Tab.ACCESS) 30 else 300
    }

    private fun due(p: Part, tab: Tab): Boolean {
        if (busy.containsKey(p)) return false
        if (p == Part.INBOX || p == Part.ACCESS) { if (bridge.code.isBlank()) return false } else if (hub.token.isBlank()) return false
        val t = last[p] ?: return true
        return SystemClock.elapsedRealtime() - t >= period(p, tab) * 1000L
    }

    /** Працює, доки її не скасують (екран закрито). Кожна частина вантажиться окремо: повільний Notion не тримає решту. */
    suspend fun run(tab: () -> Tab) = coroutineScope {
        while (true) {
            Part.entries.filter { due(it, tab()) }.forEach { p ->
                busy[p] = true
                last[p] = SystemClock.elapsedRealtime()
                launch { try { load(p) } finally { busy.remove(p) } }
            }
            withTimeoutOrNull(1000) { wake.receive() }
        }
    }

    /** Оновити зараз: після дії власника або кнопкою. */
    fun refresh(vararg parts: Part) {
        (if (parts.isEmpty()) Part.entries.toTypedArray() else parts).forEach { last.remove(it) }
        wake.trySend(Unit)
    }

    private suspend fun load(p: Part) {
        try {
            when (p) {
                Part.TASKS -> { val o = hub.tasksJson(); tasks = hub.tasks(o); net = hub.net(o); keep("tasks", o) }
                Part.CHAT -> { val o = hub.chatJson(); chat = hub.chat(o); keep("chat", o) }
                Part.TEAM -> team = hub.team()
                Part.ROOMS -> rooms = hub.rooms()
                Part.PLANS -> plans = hub.plans()
                Part.INBOX -> { asks = bridge.inbox().first; approvals = bridge.approvals() }
                Part.ACCESS -> agents = bridge.agents()
            }
            errors.remove(p)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors[p] = e.message ?: "Помилка"
        }
    }

    private suspend fun keep(name: String, o: JSONObject) = withContext(Dispatchers.IO) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$name.tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(File(dir, "$name.json"))
        }
    }
}

const val NOT_PAIRED = "«Штаб» ще не спарено. «Ще» → «Налаштування»: введи код із Termux (agi hub-pair)."

/** Недописане не зникає: ні коли хаб не відповів, ні коли Android закрив додаток. */
class Drafts(context: Context) {
    private val p = context.getSharedPreferences("drafts", Context.MODE_PRIVATE)
    operator fun get(key: String): String = p.getString(key, "") ?: ""
    operator fun set(key: String, value: String) = p.edit().apply { if (value.isEmpty()) remove(key) else putString(key, value) }.apply()

    /** Той самий текст — той самий ключ: повтор після обриву не створить другу задачу, а змінений текст створить нову. */
    fun key(vararg parts: String?): String {
        val seed = this["seed"].ifEmpty { UUID.randomUUID().toString().also { this["seed"] = it } }
        val hash = MessageDigest.getInstance("SHA-256").digest((listOf(seed) + parts).joinToString("\u0000").toByteArray())
        return "app-" + hash.joinToString("") { "%02x".format(it) }.take(48)
    }

    fun clear(vararg keys: String) { p.edit().apply { keys.forEach(::remove); remove("seed") }.apply() }

    /** Готовий текст нової задачі. Недописане до того не зникає, а лишається нижче. */
    fun prefill(text: String) { this["new.text"] = listOf(text, this["new.text"]).filter { it.isNotBlank() }.distinct().joinToString("\n\n— — —\n") }
}

/** Падіння цієї версії, про яке власник ще не знає: час, вид помилки й місце в коді. Текстів і даних там немає. */
class Crashes(context: Context) {
    private val p = context.getSharedPreferences("crash", Context.MODE_PRIVATE)
    private val updated = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0)
    var last by mutableStateOf(app.kadr.Diagnostics.last(context)?.takeIf { it != p.getString("seen", "") && at(it) >= updated })
        private set

    private fun at(line: String) = runCatching { java.time.Instant.parse(line.substringBefore(" · ")).toEpochMilli() }.getOrDefault(0)

    fun seen() { p.edit().putString("seen", last).apply(); last = null }
}

/** Які готові задачі власник уже бачив: нові результати не губляться серед старих. */
class Seen(context: Context) {
    private val p = context.getSharedPreferences("seen", Context.MODE_PRIVATE)
    var ids by mutableStateOf<Set<String>?>(p.getStringSet("done", null)?.toSet())
        private set

    private fun put(v: Set<String>) { ids = v; p.edit().putStringSet("done", v).apply() }

    fun fresh(tasks: List<Task>): List<Task> {
        val known = ids ?: return emptyList()
        return tasks.filter { it.status == DONE && it.id !in known }
    }

    /** Перший запуск: усе, що вже готове, новим не вважаємо. Задачу, яку знову взяли в роботу, потім покажемо як нову. */
    fun sync(tasks: List<Task>) {
        val known = ids ?: return put(tasks.filter { it.status == DONE }.map { it.id }.toSet())
        val reopened = tasks.filter { it.status != DONE && it.id in known }.map { it.id }
        if (reopened.isNotEmpty()) put(known - reopened.toSet())
    }

    fun add(vararg id: String) { if (id.any { it !in ids.orEmpty() }) put(((ids.orEmpty()) + id).toList().takeLast(500).toSet()) }
}
