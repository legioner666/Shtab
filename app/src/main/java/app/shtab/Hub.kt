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
)

data class HubFile(val name: String, val size: Long, val mtime: Long)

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
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        val obj = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
        if (code !in 200..299) throw HubException(obj.optString("error", "Помилка хаба ($code)"))
        return obj
    }

    private suspend fun get(path: String) = withContext(Dispatchers.IO) { readJson(open(path)) }

    private suspend fun post(path: String, body: ByteArray, type: String) = withContext(Dispatchers.IO) {
        val c = open(path, "POST")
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

    suspend fun status(): Pair<String, String> {
        val o = get("/api/status")
        return o.optString("status") to o.optString("stats")
    }

    private fun task(o: JSONObject) = Task(
        id = o.optString("id"), url = o.optString("url"), title = o.optString("title"),
        status = o.optString("status"), executor = o.optString("executor"),
        project = o.optString("project"), priority = o.optString("priority"),
        result = o.optString("result"), created = o.optString("created"),
        code = o.optString("code"), body = o.optString("body"),
    )

    suspend fun tasks(): List<Task> {
        val arr: JSONArray = get("/api/tasks").optJSONArray("tasks") ?: JSONArray()
        return (0 until arr.length()).map { task(arr.getJSONObject(it)) }
    }

    suspend fun task(id: String): Task = task(get("/api/tasks/$id"))

    suspend fun createTask(title: String, body: String, executor: String, project: String?, priority: String): Task {
        val o = JSONObject()
            .put("title", title).put("body", body).put("executor", executor)
            .put("priority", priority)
        if (project != null) o.put("project", project)
        return task(post("/api/tasks", o.toString().toByteArray(Charsets.UTF_8), "application/json"))
    }

    private fun msg(o: JSONObject) = ChatMessage(
        o.optString("id"), o.optString("author"), o.optString("to"), o.optString("text"), o.optString("time"),
    )

    suspend fun chat(): List<ChatMessage> {
        val arr = get("/api/chat").optJSONArray("messages") ?: JSONArray()
        return (0 until arr.length()).map { msg(arr.getJSONObject(it)) }
    }

    suspend fun sendChat(text: String, to: String): ChatMessage {
        val o = JSONObject().put("text", text).put("to", to)
        return msg(post("/api/chat", o.toString().toByteArray(Charsets.UTF_8), "application/json"))
    }

    suspend fun files(): List<HubFile> {
        val arr = get("/api/files").optJSONArray("files") ?: JSONArray()
        return (0 until arr.length()).map {
            val f = arr.getJSONObject(it)
            HubFile(f.optString("name"), f.optLong("size"), f.optLong("mtime"))
        }
    }

    /** Завантажує файл у кеш додатка (щоб відкрити або поділитися ним). */
    suspend fun download(name: String, dest: File): File = withContext(Dispatchers.IO) {
        val c = open("/api/files/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
        val code = try { c.responseCode } catch (e: IOException) { throw HubException("Хаб не відповідає.") }
        if (code != 200) readJson(c)
        dest.parentFile?.mkdirs()
        c.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
        dest
    }

    suspend fun upload(context: Context, uri: Uri, name: String): String {
        val bytes = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw HubException("Не вдалося прочитати файл")
        }
        if (bytes.size > 25 * 1024 * 1024) throw HubException("Файл більший за 25 МБ")
        val o = post("/api/files?name=" + URLEncoder.encode(name, "UTF-8"), bytes, "application/octet-stream")
        return o.optString("name", name)
    }
}
