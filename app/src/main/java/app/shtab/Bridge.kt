package app.shtab

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** ШІ, якому відкрито доступ до телефона через міст. */
data class AiAgent(
    val name: String,
    val author: String,
    val enabled: Boolean,
    val shtab: Boolean,
    val approval: Boolean,
    val read: List<String>,
    val write: List<String>,
    val expires: String,
    val url: String,
)

/** Звернення ШІ до власника (вкладка «Від мене»). */
data class OwnerAsk(
    val id: String, val agent: String, val author: String, val type: String, val title: String,
    val question: String, val reason: String, val recommendation: String, val options: List<String>,
    val priority: String, val taskId: String, val status: String, val snoozeUntil: Double,
    val answer: String, val note: String, val createdAt: Double, val answeredAt: Double,
    val fetchedAt: Double = 0.0,
)

data class InboxCounts(val open: Int, val snoozed: Int, val resolved: Int, val approvals: Int)

data class BridgeStatus(val version: String, val publicUrl: String, val fixedUrl: Boolean, val notionKey: Boolean)

/**
 * Клієнт адмін-порту моста pocket_mcp.py (127.0.0.1:8766). Цей порт не виходить у тунель:
 * керувати доступами можна лише з самого телефона й лише з кодом з `python ~/pocket_mcp.py pair`.
 */
class Bridge(context: Context) {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    var code: String
        get() = prefs.getString("code", "") ?: ""
        set(v) = prefs.edit().putString("code", v.trim().uppercase()).apply()

    var port: Int
        get() = prefs.getInt("port", 8766)
        set(v) = prefs.edit().putInt("port", v).apply()

    private fun open(path: String, method: String): HttpURLConnection {
        if (code.isBlank()) throw HubException("Немає коду моста. У Termux: python ~/pocket_mcp.py pair")
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 4000
        c.readTimeout = 20000
        c.setRequestProperty("X-Admin-Token", code)
        return c
    }

    private suspend fun call(path: String, method: String = "GET", body: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val c = open(path, method)
            try {
                if (body != null) {
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setFixedLengthStreamingMode(bytes.size)
                    c.outputStream.use { it.write(bytes) }
                }
                val status = c.responseCode
                val stream = if (status in 200..299) c.inputStream else c.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val obj = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
                if (status !in 200..299) throw HubException(obj.optString("error", "Помилка моста ($status)"))
                obj
            } catch (e: IOException) {
                throw HubException("Міст не відповідає. У Termux запусти: ~/start_mcp.sh")
            }
        }

    suspend fun editTask(task: Task, status: String, reply: String) {
        val body = JSONObject().put("code", task.code.ifBlank { task.id })
            .put("status", status).put("reply", reply)
        if (task.id.replace("-", "").matches(Regex("[a-fA-F0-9]{32}"))) body.put("page", task.id)
        if (!call("/admin/task", "POST", body).getBoolean("saved")) throw HubException("Не збережено")
    }

    private fun list(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    private fun agent(o: JSONObject) = AiAgent(
        expires = o.optString("expires"),
        name = o.optString("name"), author = o.optString("author"),
        approval = o.optBoolean("approval"),
        enabled = o.optBoolean("enabled", true), shtab = o.optBoolean("shtab", false),
        read = list(o.optJSONArray("read")), write = list(o.optJSONArray("write")), url = o.optString("url"),
    )

    suspend fun status(): BridgeStatus {
        val o = call("/admin/status")
        return BridgeStatus(
            o.optString("version"), o.optString("public_url"),
            o.optBoolean("public_url_fixed"), o.optBoolean("notion_key"),
        )
    }

    suspend fun agents(): List<AiAgent> {
        val arr = call("/admin/agents").optJSONArray("agents") ?: JSONArray()
        return (0 until arr.length()).map { agent(arr.getJSONObject(it)) }
    }

    suspend fun add(name: String, author: String, read: List<String>, write: List<String>, shtab: Boolean, hours: Int): AiAgent =
        agent(
            call(
                "/admin/agents", "POST",
                JSONObject().put("name", name).put("author", author)
                    .put("expires", if (hours == 0) "" else java.time.Instant.now().plusSeconds(hours * 3600L).toString())
                    .put("read", JSONArray(read)).put("write", JSONArray(write)).put("shtab", shtab),
            )
        )

    private fun enc(n: String) = URLEncoder.encode(n, "UTF-8").replace("+", "%20")

    suspend fun update(name: String, changes: JSONObject): AiAgent = agent(call("/admin/agents/${enc(name)}", "POST", changes))

    suspend fun setEnabled(name: String, on: Boolean) = update(name, JSONObject().put("enabled", on))

    suspend fun setShtab(name: String, on: Boolean) = update(name, JSONObject().put("shtab", on))

    private fun ask(o: JSONObject) = OwnerAsk(
        id = o.optString("id"), agent = o.optString("agent"), author = o.optString("author"),
        type = o.optString("type"), title = o.optString("title"), question = o.optString("question"),
        reason = o.optString("reason"), recommendation = o.optString("recommendation"),
        options = list(o.optJSONArray("options")), priority = o.optString("priority"),
        taskId = o.optString("task_id"), status = o.optString("status"),
        snoozeUntil = o.optDouble("snooze_until", 0.0).let { if (it.isNaN()) 0.0 else it },
        answer = o.optString("answer").let { if (it == "null") "" else it },
        note = o.optString("note").let { if (it == "null") "" else it },
        createdAt = o.optDouble("created_at", 0.0), answeredAt = o.optDouble("answered_at", 0.0).let { if (it.isNaN()) 0.0 else it },
        fetchedAt = o.optDouble("fetched_at", 0.0).let { if (it.isNaN()) 0.0 else it },
    )

    suspend fun inbox(): Pair<List<OwnerAsk>, InboxCounts> {
        val o = call("/admin/inbox")
        val arr = o.optJSONArray("asks") ?: JSONArray()
        val c = o.optJSONObject("counts") ?: JSONObject()
        return (0 until arr.length()).map { ask(arr.getJSONObject(it)) } to
            InboxCounts(c.optInt("open"), c.optInt("snoozed"), c.optInt("resolved"), c.optInt("approvals"))
    }

    suspend fun openAskIds(): List<String> = inbox().first.filter { it.status == "open" }.map { it.id }

    suspend fun answerAsk(id: String, answer: String) {
        call("/admin/asks/${enc(id)}/answer", "POST", JSONObject().put("answer", answer))
    }

    suspend fun snoozeAsk(id: String, untilEpochSec: Long) {
        call("/admin/asks/${enc(id)}/snooze", "POST", JSONObject().put("until", untilEpochSec))
    }

    suspend fun cancelAsk(id: String) {
        call("/admin/asks/${enc(id)}/cancel", "POST", JSONObject())
    }

    suspend fun approvals(): List<JSONObject> {
        val arr = call("/admin/approvals").getJSONArray("pending")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    suspend fun decide(id: String, yes: Boolean) {
        val action = if (yes) "approve" else "reject"
        call("/admin/approvals/${enc(id)}/$action", "POST", JSONObject())
    }

    suspend fun setFolders(name: String, read: List<String>, write: List<String>) =
        update(name, JSONObject().put("read", JSONArray(read)).put("write", JSONArray(write)))

    suspend fun newToken(name: String): AiAgent = agent(call("/admin/agents/${enc(name)}/token", "POST", JSONObject()))

    suspend fun delete(name: String) {
        call("/admin/agents/${enc(name)}/delete", "POST", JSONObject())
    }

    suspend fun panic(): Int = call("/admin/panic", "POST", JSONObject()).getInt("disabled")

    suspend fun log(): List<String> = list(call("/admin/log").optJSONArray("lines"))

    suspend fun pendingIds(): List<String> {
        val arr = call("/admin/approvals").getJSONArray("pending")
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }
    }

    suspend fun setPublicUrl(url: String): String =
        call("/admin/public_url", "POST", JSONObject().put("url", url)).optString("public_url")
}
