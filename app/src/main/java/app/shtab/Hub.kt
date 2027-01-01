package app.shtab

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Задача з бази «Завдання ШІ». */
data class Task(
    val id: String,
    val url: String,
    val title: String,
    val status: String,
    val executor: String,
    val project: String,
    val priority: String,
    val result: String,
    val created: String,
    val code: String,
    val body: String = "",
    /** Створено не в додатку (наприклад, GPT прямо в Notion). */
    val outside: Boolean = false,
)

/** Відкрита тема обговорення: хто скільки разів уже висловився. */
data class Talk(val topic: String, val limit: Int, val closing: Boolean, val counts: List<Pair<String, Int>>)

data class MsgRoom(val room: String, val mine: Boolean, val unread: Int, val last: String, val at: Double)

data class Msg(val id: Long, val author: String, val text: String, val at: Double)

data class TeamState(val paused: Boolean, val talk: Talk?)

data class HubFile(val name: String, val size: Long, val mtime: Long)

data class HubFolder(val dir: String, val dirs: List<String>, val files: List<HubFile>, val more: Int)

/** План Pocket AGI, який чекає рішення власника. [hash] прив'язує рішення саме до цього плану. */
data class Plan(val id: Long, val goal: String, val steps: List<String>, val hash: String, val created: String)

data class Health(
    val hub: String, val daemon: Boolean, val stopped: Boolean, val paused: Boolean, val model: Boolean, val panel: Boolean,
    val notionKey: Boolean, val notionError: String, val coreBackup: Long, val ownBackup: Long, val freeGb: Double,
)

/** Чи свіжі дані з Notion: без зв'язку хаб віддає останні відомі. */
data class Net(val offline: Boolean = false, val at: Long = 0)

data class ChatMessage(val id: String, val author: String, val to: String, val text: String, val time: String)

class HubException(message: String) : Exception(message)

/**
 * Клієнт локального хаба Pocket AGI (127.0.0.1). Хаб тримає ключ Notion у Termux,
 * додаток знає лише код спарювання.
 */
class Hub(context: Context) {
    private val prefs = context.getSharedPreferences("hub", Context.MODE_PRIVATE)

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(v) = prefs.edit().putString("token", v.trim().uppercase()).apply()

    var port: Int
        get() = prefs.getInt("port", 8091)
        set(v) = prefs.edit().putInt("port", v).apply()

    val panelUrl = "http://127.0.0.1:8090/"

    private fun open(path: String, method: String = "GET"): HttpURLConnection {
        if (token.isBlank()) throw HubException("Немає коду спарювання. Налаштування → введи код з «agi hub-pair».")
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 4000
        c.readTimeout = 90000
        c.setRequestProperty("X-Hub-Token", token)
        return c
    }

    private fun readJson(c: HttpURLConnection): JSONObject {
        val code = try {
            c.responseCode
        } catch (e: IOException) {
            throw HubException("Хаб не відповідає. Перевір у Termux: agi status (має бути «Хаб «Штабу»: працює»).")
        }
        val text = try {
            (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        } catch (e: IOException) { throw HubException("Відповідь хаба обірвалась, спробуй ще раз.") }
        val obj = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
        if (code !in 200..299) {
            val why = obj.optString("error", "Помилка хаба ($code)")
            // Старий хаб не знає нових запитів: кажемо, що зробити, а не «невідомий запит».
            throw HubException(if (code == 404 && why == "невідомий запит") OLD_TERMUX else why)
        }
        return obj
    }

    private suspend fun get(path: String) = withContext(Dispatchers.IO) { readJson(open(path)) }

    private suspend fun post(path: String, body: ByteArray, type: String, key: String = "") = withContext(Dispatchers.IO) {
        val c = open(path, "POST")
        if (key.isNotBlank()) c.setRequestProperty("Idempotency-Key", key)
        c.doOutput = true
        c.setRequestProperty("Content-Type", type)
        c.setFixedLengthStreamingMode(body.size)
        try {
            c.outputStream.use { it.write(body) }
        } catch (e: IOException) {
            throw HubException("Хаб не відповідає. Перевір у Termux: agi status.")
        }
        readJson(c)
    }

    suspend fun ping(): Boolean = get("/api/ping").optBoolean("notion", false)

    suspend fun health(): Health {
        val o = get("/api/health")
        return Health(
            o.optString("hub"), o.optBoolean("daemon"), o.optBoolean("stopped"), o.optBoolean("paused"), o.optBoolean("model"),
            o.optBoolean("panel"), o.optBoolean("notion_key"), o.optString("notion_error"), o.optLong("core_backup"),
            o.optLong("own_backup"), o.optDouble("free_gb", 0.0),
        )
    }

    suspend fun plans(): List<Plan> = items(get("/api/plans"), "plans").map {
        val s = it.optJSONArray("steps") ?: JSONArray()
        Plan(it.optLong("id"), it.optString("goal"), (0 until s.length()).map(s::optString), it.optString("hash"), it.optString("created"))
    }

    suspend fun decidePlan(p: Plan, approve: Boolean): String =
        send("/api/plans/${p.id}", JSONObject().put("decision", if (approve) "approve" else "reject").put("hash", p.hash)).optString("status")

    suspend fun status(): Pair<String, String> {
        val o = get("/api/status")
        return o.optString("status") to o.optString("stats")
    }

    private fun task(o: JSONObject) = Task(
        id = o.optString("id"), url = o.optString("url"), title = o.optString("title"),
        status = o.optString("status"), executor = o.optString("executor"),
        project = o.optString("project"), priority = o.optString("priority"),
        result = o.optString("result"), created = o.optString("created"),
        code = o.optString("code"), body = o.optString("body"), outside = o.optBoolean("outside"),
    )

    /** Сира відповідь: «Live» ще й зберігає її, щоб наступного разу показати дані одразу. */
    suspend fun tasksJson(): JSONObject = get("/api/tasks")
    suspend fun chatJson(): JSONObject = get("/api/chat")
    fun net(o: JSONObject) = Net(o.optBoolean("offline"), o.optLong("at"))
    fun tasks(o: JSONObject): List<Task> = items(o, "tasks").map(::task)
    fun chat(o: JSONObject): List<ChatMessage> = items(o, "messages").map(::msg)

    suspend fun tasks(): List<Task> = tasks(tasksJson())

    suspend fun task(id: String): Task = task(get("/api/tasks/$id"))

    /** [key] однаковий для повтору того самого тексту: якщо відповідь загубилась, другої задачі не буде. */
    suspend fun createTask(title: String, body: String, executor: String, project: String?, priority: String, key: String): Task {
        val o = JSONObject()
            .put("title", title).put("body", body).put("executor", executor)
            .put("priority", priority)
        if (project != null) o.put("project", project)
        return task(post("/api/tasks", o.toString().toByteArray(Charsets.UTF_8), "application/json", key))
    }

    private suspend fun send(path: String, o: JSONObject) = post(path, o.toString().toByteArray(Charsets.UTF_8), "application/json")

    suspend fun editTask(id: String, status: String = "", executor: String = "", reply: String = ""): Task =
        task(send("/api/tasks/$id", JSONObject().put("status", status).put("executor", executor).put("reply", reply)))

    private fun team(o: JSONObject): TeamState {
        val t = o.optJSONObject("talk")
        val n = t?.optJSONObject("counts")
        val who = t?.optJSONArray("who")
        return TeamState(o.optBoolean("paused"), t?.let {
            Talk(it.optString("topic"), it.optInt("limit", 3), it.optString("status") == "closing",
                (0 until (who?.length() ?: 0)).map { i -> who!!.getString(i) to (n?.optInt(who.getString(i)) ?: 0) })
        })
    }

    suspend fun team(): TeamState = team(get("/api/team"))

    suspend fun pause(on: Boolean) = team(send("/api/team", JSONObject().put("paused", on)))

    suspend fun startTalk(topic: String, who: List<String>, limit: Int) =
        team(send("/api/talk", JSONObject().put("topic", topic).put("who", JSONArray(who)).put("limit", limit)))

    private fun items(o: JSONObject, key: String): List<JSONObject> {
        val a = o.optJSONArray(key) ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    suspend fun rooms(): List<MsgRoom> = items(get("/api/msg/rooms"), "rooms").map {
        val last = it.optJSONObject("last")
        MsgRoom(it.optString("room"), it.optBoolean("mine"), it.optInt("unread"),
            last?.let { m -> m.optString("author") + ": " + m.optString("text").replace('\n', ' ') } ?: "", last?.optDouble("at", 0.0) ?: 0.0)
    }

    suspend fun messages(room: String): List<Msg> =
        items(get("/api/msg?room=" + URLEncoder.encode(room, "UTF-8")), "messages")
            .map { Msg(it.optLong("id"), it.optString("author"), it.optString("text"), it.optDouble("at", 0.0)) }

    suspend fun sendMsg(to: String, text: String) { send("/api/msg", JSONObject().put("to", to).put("text", text)) }

    suspend fun endTalk(stop: Boolean) = team(send(if (stop) "/api/talk/stop" else "/api/talk/finish", JSONObject()))

    private fun msg(o: JSONObject) = ChatMessage(
        o.optString("id"), o.optString("author"), o.optString("to"), o.optString("text"), o.optString("time"),
    )

    suspend fun chat(): List<ChatMessage> = chat(chatJson())

    suspend fun sendChat(text: String, to: String): ChatMessage {
        val o = JSONObject().put("text", text).put("to", to)
        return msg(post("/api/chat", o.toString().toByteArray(Charsets.UTF_8), "application/json"))
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    suspend fun files(dir: String): HubFolder {
        val o = get("/api/files?dir=" + enc(dir))
        return HubFolder(
            dir, items(o, "dirs").map { it.optString("name") },
            items(o, "files").map { HubFile(it.optString("name"), it.optLong("size"), it.optLong("mtime")) }, o.optInt("more"),
        )
    }

    /** Завантажує файл у кеш додатка (щоб відкрити або поділитися ним). */
    suspend fun download(path: String, dest: File): File = withContext(Dispatchers.IO) {
        val c = open("/api/files/" + path.split('/').joinToString("/") { enc(it) })
        val code = try { c.responseCode } catch (e: IOException) { throw HubException("Хаб не відповідає.") }
        if (code != 200) readJson(c)
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        try {
            c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
        } catch (e: IOException) {
            part.delete(); throw HubException("Файл не завантажився, спробуй ще раз.")
        }
        part.renameTo(dest)
        dest
    }

    /** Передає файл частинами: великий файл не займає пам'ять телефона цілком. */
    suspend fun upload(context: Context, uri: Uri, name: String, dir: String): String = withContext(Dispatchers.IO) {
        val limit = 25L * 1024 * 1024
        fun input() = context.contentResolver.openInputStream(uri) ?: throw HubException("Не вдалося прочитати файл")
        var temp: File? = null
        try {
            var size = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1
            if (size < 0) { // хмарні файли не кажуть свого розміру наперед
                temp = File.createTempFile("up", null, context.cacheDir)
                input().use { i -> temp!!.outputStream().use { o ->
                    val buf = ByteArray(65536)
                    var n = i.read(buf)
                    size = 0
                    while (n >= 0 && size <= limit) { o.write(buf, 0, n); size += n; n = i.read(buf) }
                } }
            }
            if (size > limit) throw HubException("Файл більший за 25 МБ")
            val c = open("/api/files?name=${enc(name)}&dir=${enc(dir)}", "POST")
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setFixedLengthStreamingMode(size)
            (temp?.inputStream() ?: input()).use { i -> c.outputStream.use { i.copyTo(it) } }
            readJson(c).optString("name", name)
        } catch (e: IOException) {
            throw HubException("Передачу перервано, спробуй ще раз.")
        } finally { temp?.delete() }
    }
}

const val OLD_TERMUX = "Частина в Termux старіша за додаток — онови її файлом shtab_termux.py"
