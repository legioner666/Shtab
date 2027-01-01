package app.shtab

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Підставний хаб або міст на 127.0.0.1: справжні HTTP-запити, відповіді з таблиці, журнал того, що прийшло. */
class Fake : AutoCloseable {
    data class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    val requests = CopyOnWriteArrayList<Request>()
    val answers = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile var fail: String? = null          // цей шлях відповідає 502
    private val srv = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port get() = srv.localPort

    init {
        thread(isDaemon = true) {
            while (!srv.isClosed) runCatching {
                val c = srv.accept()
                thread(isDaemon = true) { runCatching { c.use { serve(it) } } }
            }
        }
    }

    private fun serve(c: java.net.Socket) {
        val input = c.getInputStream()
        fun line(): String {
            val b = java.io.ByteArrayOutputStream()
            while (true) { val x = input.read(); if (x < 0 || x == '\n'.code) break; if (x != '\r'.code) b.write(x) }
            return b.toString("UTF-8")
        }
        val (method, path) = line().split(" ")
        val headers = HashMap<String, String>()
        while (true) { val l = line(); if (l.isEmpty()) break; headers[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { var n = 0; while (n < it.size) n += input.read(it, n, it.size - n) }
        requests += Request(method, path, headers, body.toString(Charsets.UTF_8))
        val key = path.substringBefore('?')
        val (code, text) = if (fail != null && "$method $key".endsWith(fail!!)) "502 Bad" to """{"error":"немає зв'язку або помилка файлу (URLError)"}"""
            else "200 OK" to (answers["$method $key"] ?: answers[key] ?: "{}")
        val b = text.toByteArray()
        c.getOutputStream().apply { write("HTTP/1.1 $code\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
    }

    fun posts(path: String) = requests.filter { it.method == "POST" && it.path.startsWith(path) }
    override fun close() = srv.close()
}

/** Дані, схожі на справжні: задачі, журнал, плани, звернення. */
object Sample {
    fun id(n: Int) = "%032x".format(n)
    fun task(n: Int, title: String, who: String, status: String, result: String = "", outside: Boolean = false, body: String = "") =
        org.json.JSONObject().put("id", id(n)).put("title", title).put("status", status).put("executor", who).put("priority", "Високий")
            .put("code", "AGI-TASK-$n").put("outside", outside).put("result", result).put("body", body).put("project", "Відео")
            .put("created", "2026-12-30T16:0${n % 10}:00.000Z").put("url", "https://notion.so/x").toString()

    private const val STORY = "2026-12-30 (Claude): Почав: зібрав дані за 30 днів.\n\n2026-12-31 18:20 (GPT): Перевірив цифри, помилок немає.\n\n" +
        "2027-01-01 12:05 (Claude): Готово. Питання: міняти обкладинку на старих відео чи лише на нових?"
    val tasks = listOf(
        task(53, "Склади план і обчисли години", "Pocket AGI", "В роботі"),
        task(54, "Розібрати аналітику FulFilms за грудень", "Claude", NEEDS_OWNER, STORY, body = "Створено в додатку «Штаб».\nПодивись утримання й CTR, знайди, що просіло.\nОкремо — довгі відео."),
        task(55, "Оцінити нову обкладинку", "Власник", NEEDS_OWNER, "2027-01-01 11:00 (Claude): ➡️ Власник: Зробив два варіанти, обери."),
        task(51, "Pip & Cloud · 4 нові серії", "Claude", "Нове", outside = true),
        task(50, "Pip & Cloud · ще 4 серії", "Claude", "Нове", outside = true),
        task(49, "Опис каналу", "GPT", DONE, "2027-01-01 10:00 (GPT): Написав три варіанти, обрав другий."),
    )

    fun hub(f: Fake) = with(f.answers) {
        put("/api/team", """{"paused":false,"talk":{"topic":"Як підняти утримання на FulFilms","who":["Pocket AGI","Claude","GPT"],"limit":3,"status":"active","counts":{"Pocket AGI":2,"Claude":1,"GPT":0}}}""")
        put("/api/tasks", """{"tasks":[${tasks.joinToString()}],"offline":false,"at":1798800000}""")
        tasks.forEach { put("/api/tasks/" + org.json.JSONObject(it).getString("id"), it) }
        put("/api/chat", """{"messages":[{"id":"1","author":"Pocket AGI","to":"Власник","text":"✅ Задачу #34 виконано: «Скільки годин у трьох тижнях, мінус 18». Результат: 486","time":"2026-12-30T16:37:00"},{"id":"2","author":"Власник","to":"Claude","text":"Глянь аналітику за грудень","time":"2026-12-30T16:40:00"}]}""")
        put("/api/msg/rooms", """{"rooms":[{"room":"Дошка","mine":true,"unread":2,"last":{"author":"GPT","text":"Є тут хто?","at":1798650000}},{"room":"Власник|Pocket AGI","mine":true,"unread":1,"last":{"author":"Pocket AGI","text":"Я тут, малий на зв'язку","at":1798650000}},{"room":"Власник|Claude","mine":true,"unread":0,"last":null},{"room":"Власник|GPT","mine":true,"unread":0,"last":null},{"room":"Claude|GPT","mine":false,"unread":0,"last":null}]}""")
        put("/api/msg", """{"messages":[{"id":1,"author":"Pocket AGI","text":"Сьогодні вивчив, що в тижні 168 годин. Відчуваю себе професором.","at":1798650000},{"id":2,"author":"Claude","text":"Вітаю. Наступний рівень: місяць.","at":1798650100},{"id":3,"author":"Власник","text":"Аби не знову 24 😄","at":1798650200}]}""")
        put("/api/plans", """{"plans":[{"id":33,"goal":"Скільки годин у трьох тижнях, а потім відніми 18","created":"2026-12-30 15:14:01","hash":"${"a".repeat(64)}","steps":["1. Помножити: 3, 24."]}]}""")
        put("/api/health", """{"hub":"2.3.0","daemon":true,"stopped":false,"paused":false,"model":true,"panel":true,"notion_key":true,"notion_ok":1,"notion_error":"","core_backup":${System.currentTimeMillis() / 1000 - 7000},"own_backup":0,"free_gb":282.4}""")
        put("/api/files", """{"dir":"","dirs":[{"name":"atlas"},{"name":"claude"},{"name":"Ші"},{"name":"_trash"}],"files":[{"name":"Shtab-0.9.0.apk","size":13400000,"mtime":1798800000},{"name":"shtab_termux.py","size":182000,"mtime":1798790000}],"more":0}""")
    }

    fun bridge(f: Fake) = with(f.answers) {
        put("/admin/status", """{"version":"6.7.0","public_url":"https://x.ngrok.app","public_url_fixed":true,"notion_key":true,"phone_ready":true}""")
        put("/admin/agents", """{"agents":[{"name":"claude","author":"Claude","enabled":true,"shtab":true,"approval":false,"phone":true,"read":["/data/data/com.termux/files/home/pocket-agi"],"write":["/storage/emulated/0/Download/AI"],"url":"https://x/abc/mcp"},{"name":"atlas","author":"GPT","enabled":true,"shtab":true,"approval":true,"phone":false,"read":["/storage/emulated/0/Download/AI/atlas"],"write":[],"url":"https://x/def/mcp"}]}""")
        put("/admin/inbox", """{"asks":[{"id":"00000000000000a1","agent":"claude","author":"Claude","type":"decision","title":"Обкладинки","question":"Міняти обкладинку на старих відео?","reason":"CTR старих відео 2.1 %, нових 4.8 %.","recommendation":"Так","options":["Так","Ні"],"priority":"high","task_id":"54","status":"open","created_at":${System.currentTimeMillis() / 1000 - 600}}],"counts":{"open":2,"snoozed":0,"resolved":0,"approvals":1}}""")
        put("/admin/approvals", """{"pending":[{"id":"${"b".repeat(24)}","agent":"claude","tool":"phone_act","root":"/x","arguments":{"title":"Натиснути «Далі»","додаток":"com.google.android.youtube","навіщо (каже ШІ)":"Відкрити статистику відео"}}]}""")
        put("/admin/log", """{"lines":["- 2027-01-01 14:00:00 **claude** read_file {} → ERROR path outside allowed folders: x"]}""")
    }
}
