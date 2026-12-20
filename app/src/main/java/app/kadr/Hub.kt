package app.kadr

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Locale

class ExpiredCode : IllegalStateException("Штаб не прийняв код. Отримайте новий через agi hub-pair.")

val agents = listOf("GPT", "Claude", "Pocket AGI", "Власник")

data class Order(val title:String, val details:String, val executor:String) {
    fun json(): JSONObject {
        require(title.isNotBlank() && title.length<=200 && details.length<=1800 && executor in agents)
        return JSONObject().put("title",title.trim()).put("body",details.trim()).put("executor",executor)
            .put("project","Відео").put("priority","Середній")
    }
}

// This client deliberately does not implement admin, files, chat or approval methods.
class Hub(code: String, private val connect: (URL) -> HttpURLConnection = {
    it.openConnection(Proxy.NO_PROXY) as HttpURLConnection
}) {
    private val token = code.trim().uppercase(Locale.ROOT)
    init { require(token.isNotBlank() && token.length <= 160 && token.all { it.code in 33..126 }) { "Перевірте код спарювання" } }

    private fun call(path: String, data: JSONObject? = null): JSONObject {
        val conn = connect(URL("http://127.0.0.1:8091/api/$path"))
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 3500
            conn.readTimeout = if (data == null) 15000 else 60000
            conn.setRequestProperty("X-Hub-Token", token)
            if (data != null) {
                val bytes = data.toString().toByteArray(Charsets.UTF_8)
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
                conn.outputStream.use { it.write(bytes) }
            }
            when (conn.responseCode) {
                401,403 -> throw ExpiredCode()
                in 300..399 -> error("Хаб перенаправляє запит. З’єднання зупинено")
                in 200..299 -> Unit
                else -> error("Хаб повернув помилку ${conn.responseCode}")
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                val buf = CharArray(4096)
                val result = StringBuilder()
                while(true) {
                    val n = r.read(buf)
                    if(n<0) break
                    check(result.length+n<=512_000) { "Відповідь хаба завелика" }
                    result.append(buf,0,n)
                }
                result.toString()
            }
            return try { JSONObject(text) } catch (_:Exception) { error("Хаб повернув некоректну відповідь") }
        } catch (_:IOException) {
            error(if(data==null) "Немає зв’язку зі Штабом. У Termux перевірте agi status"
                else "Немає підтвердження. Перед повтором перевірте завдання у Штабі")
        } finally { conn.disconnect() }
    }

    fun ping(): Boolean {
        val reply = call("ping")
        check(reply.opt("notion") is Boolean) { "Не вдалося розпізнати хаб Штабу" }
        return reply.optBoolean("notion",false)
    }
    private fun ticket(eid:String, o:JSONObject):Ticket {
        val id = o.optString("id")
        check(!o.isNull("id") && id.matches(Regex("[a-zA-Z0-9_-]{1,100}"))) { "Немає номера завдання. Перевірте Штаб" }
        return Ticket(eid,id,o.optString("title").take(200),o.optString("executor").take(80),
            o.optString("status","Нове").take(80),o.optString("result").take(15000),o.optString("code").take(50))
    }
    fun create(eid:String, order:Order) = ticket(eid,call("tasks",order.json())).let { t ->
        t.copy(title=t.title.ifBlank { order.title }, agent=t.agent.ifBlank { order.executor })
    }
    fun refresh(old:Ticket): Ticket {
        require(old.id.matches(Regex("[a-zA-Z0-9_-]{1,100}")))
        val current = ticket(old.episodeId,call("tasks/${old.id}"))
        check(current.id==old.id) { "Хаб повернув інше завдання" }
        return current.copy(title=current.title.ifBlank { old.title }, agent=current.agent.ifBlank { old.agent }, code=current.code.ifBlank { old.code })
    }
}
