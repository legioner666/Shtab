package app.kadr

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.UUID

class ExpiredCode : IllegalStateException("Штаб відхилив запит. Перевірте код і підтримку v2. Для старого хаба є режим сумісності.")
val agents=listOf("GPT","Claude","Pocket AGI","Власник")

data class Order(val title:String,val details:String,val executor:String) {
    fun json():JSONObject {
        require(title.isNotBlank() && title.length<=200) { "Введіть назву завдання до 200 символів" }
        require(details.length<=1800) { "Скоротіть текст завдання до 1800 символів" }
        require(executor in agents) { "Оберіть виконавця зі списку" }
        return JSONObject().put("title",title.trim()).put("body",details.trim()).put("executor",executor)
            .put("project","Відео").put("priority","Середній")
    }
}
object HubAuth {
    private fun hex(bytes:ByteArray)=bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    fun digest(b:ByteArray)=hex(MessageDigest.getInstance("SHA-256").digest(b))
    fun sign(secret:String,text:String):String=Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(secret.toByteArray(),"HmacSHA256"))
        hex(doFinal(text.toByteArray()))
    }
}

class Hub(code:String, val legacy:Boolean=false, private val connect:(URL)->HttpURLConnection={
    it.openConnection(Proxy.NO_PROXY) as HttpURLConnection
}) {
    private val token=code.trim()
    init { require(token.isNotBlank() && token.length<=160 && token.all { it.code in 33..126 }) { "Перевірте код спарювання" } }

    private fun call(path:String,data:JSONObject?=null,requestId:String?=null):JSONObject {
        val endpoint="/api/$path"
        val conn=connect(URL("http://127.0.0.1:8091$endpoint"))
        val body=data?.toString()?.toByteArray() ?: ByteArray(0)
        val ts=(System.currentTimeMillis()/1000).toString()
        val method=if(data==null) "GET" else "POST"
        val nonce=UUID.randomUUID().toString()
        val signature=HubAuth.sign(token,"$method|$endpoint|$ts|${HubAuth.digest(body)}")
        try {
            conn.instanceFollowRedirects=false
            conn.useCaches=false
            conn.connectTimeout=3500
            conn.readTimeout=if(data==null) 15000 else 60000
            conn.requestMethod=method
            if(legacy) conn.setRequestProperty("X-Hub-Token",token)
            else {
                conn.setRequestProperty("X-Hub-Ts",ts)
                conn.setRequestProperty("X-Hub-Sig",signature)
                conn.setRequestProperty("X-Hub-Nonce",nonce)
            }
            if(requestId!=null) conn.setRequestProperty("Idempotency-Key",requestId)
            if(data!=null) {
                conn.doOutput=true
                conn.setFixedLengthStreamingMode(body.size)
                conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
                conn.outputStream.use { it.write(body) }
            }
            when(val response=conn.responseCode) {
                401,403 -> throw ExpiredCode()
                409 -> error("Штаб ще не підтвердив попередній запит. Перевірте задачу в Notion.")
                in 300..399 -> error("Штаб перенаправляє запит. З’єднання зупинено")
                in 200..299 -> Unit
                else -> error("Штаб повернув помилку $response")
            }
            val text=conn.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                val buf=CharArray(4096)
                val result=StringBuilder()
                while(true) {
                    val n=r.read(buf)
                    if(n<0) break
                    check(result.length+n<=512_000) { "Відповідь Штабу завелика" }
                    result.append(buf,0,n)
                }
                result.toString()
            }
            if(!legacy) {
                val expected=HubAuth.sign(token,"v2|$signature|$nonce|${HubAuth.digest(text.toByteArray())}")
                val got=conn.getHeaderField("X-Hub-Reply").orEmpty()
                check(MessageDigest.isEqual(expected.toByteArray(),got.toByteArray())) {
                    "Підпис Штабу не підтверджено. Перевірте доповнення v2."
                }
            }
            return try { JSONObject(text) } catch (_:Exception) { error("Штаб повернув некоректну відповідь") }
        } catch (_:IOException) {
            error(if(data==null) "Немає зв’язку зі Штабом. У Termux перевірте agi status"
                else "Немає підтвердження. Запит збережено. Перевірте статус у Штабі.")
        } finally { conn.disconnect() }
    }

    fun ping():Boolean {
        val reply=call("ping")
        check(reply.opt("notion") is Boolean) { "Не вдалося розпізнати хаб Штабу" }
        return reply.getBoolean("notion")
    }
    private fun ticket(eid:String,o:JSONObject):Ticket {
        val id=o.optString("id")
        check(!o.isNull("id") && id.matches(Regex("[a-zA-Z0-9_-]{1,100}"))) { "Немає номера завдання. Перевірте Штаб" }
        fun field(name:String,limit:Int)=(o.opt(name) as? String).orEmpty().take(limit)
        return Ticket(eid,id,field("title",200),field("executor",80),field("status",80),
            field("result",15000),field("code",50))
    }
    fun create(eid:String, order:Order, requestId:String):Ticket {
        require(runCatching { UUID.fromString(requestId).toString()==requestId }.getOrDefault(false)) { "Невірний номер запиту" }
        val payload=order.json().put("episode_id",eid).put("request_id",requestId)
        val t=ticket(eid,call("tasks",payload,requestId))
        return t.copy(title=t.title.ifBlank { order.title },agent=t.agent.ifBlank { order.executor },
            status=t.status.ifBlank { "Нове" },requestId=requestId)
    }
    fun refresh(old:Ticket):Ticket {
        require(!old.pending && old.id.matches(Regex("[a-zA-Z0-9_-]{1,100}"))) { "Спочатку перевірте передачу завдання" }
        val current=ticket(old.episodeId,call("tasks/${old.id}"))
        check(current.id==old.id) { "Штаб повернув інше завдання" }
        return current.copy(title=current.title.ifBlank { old.title }, agent=current.agent.ifBlank { old.agent },
            code=current.code.ifBlank { old.code },status=current.status.ifBlank { old.status },
            result=current.result.ifBlank { old.result },requestId=old.requestId,kind=old.kind,updated=old.updated)
    }
}
