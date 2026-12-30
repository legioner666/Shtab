package app.shtab

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Знімки екранів на JVM (Robolectric): розмір як у POCO F7 (411 dp). Не замінює перевірку на телефоні. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h890dp-xxhdpi", application = android.app.Application::class)
class ScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private fun app(start: (Tab) -> Unit = {}) {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val studio = app.kadr.StudioModel(ctx)
        rule.setContent { MaterialTheme(colorScheme = Colors) { App(Hub(ctx), Bridge(ctx), studio) } }
    }

    @Test fun video() {
        app()
        rule.onNodeWithText("Ще").performClick()
        rule.onNodeWithText("Відео").performClick()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/shots/video.png")
    }

    @Test fun tasks() {
        app()
        rule.onNodeWithText("Задачі").performClick()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/shots/tasks.png")
    }

    @Test fun more() {
        app()
        rule.onNodeWithText("Ще").performClick()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/shots/more.png")
    }

    /** Справжні запити до підставного хаба на 127.0.0.1: екрани з даними. */
    private fun live(tab: String, shot: String, then: () -> Unit = {}) {
        fun task(id: Int, title: String, who: String, status: String, outside: Boolean) =
            """{"id":"${"%032x".format(id)}","title":"$title","status":"$status","executor":"$who","priority":"Високий","code":"AGI-TASK-$id","outside":$outside}"""
        val answers = mapOf(
            "/api/team" to """{"paused":false,"talk":{"topic":"Як підняти утримання на FulFilms","who":["Pocket AGI","Claude","GPT"],"limit":3,"status":"active","counts":{"Pocket AGI":2,"Claude":1,"GPT":0}}}""",
            "/api/tasks" to """{"tasks":[${task(53, "Склади план і обчисли години", "Pocket AGI", "В роботі", false)},${task(51, "Pip & Cloud · 4 нові серії", "Claude", "Нове", true)},${task(50, "Pip & Cloud · ще 4 серії", "Claude", "Нове", true)},${task(9, "Стара", "GPT", "Готово", false)}]}""",
            "/api/chat" to """{"messages":[{"id":"1","author":"Pocket AGI","to":"Власник","text":"П'ять тижнів — це 840 годин. Віднімаємо 40: 800.","time":"2026-12-30T16:37:00"}]}""",
            "/api/msg/rooms" to """{"rooms":[{"room":"Дошка","mine":true,"unread":2,"last":{"author":"GPT","text":"Є тут хто?","at":1798650000}},{"room":"Власник|Pocket AGI","mine":true,"unread":1,"last":{"author":"Pocket AGI","text":"Я тут, малий на зв'язку","at":1798650000}},{"room":"Власник|Claude","mine":true,"unread":0,"last":null},{"room":"Власник|GPT","mine":true,"unread":0,"last":null},{"room":"Claude|GPT","mine":false,"unread":0,"last":null}]}""",
            "/api/msg" to """{"messages":[{"id":1,"author":"Pocket AGI","text":"Сьогодні вивчив, що в тижні 168 годин. Відчуваю себе професором.","at":1798650000},{"id":2,"author":"Claude","text":"Вітаю. Наступний рівень: місяць.","at":1798650100},{"id":3,"author":"Власник","text":"Аби не знову 24 😄","at":1798650200}]}""",
        )
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (!srv.isClosed) runCatching {
                srv.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    val path = r.readLine().split(" ")[1].substringBefore('?')
                    while (r.readLine().isNotEmpty()) Unit
                    val b = (answers[path] ?: "{}").toByteArray()
                    c.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush()
                    }
                }
            }
        }
        try {
            val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
            Hub(ctx).apply { token = "TEST"; port = srv.localPort }
            app()
            rule.onAllNodesWithText(tab)[0].performClick()
            settle(); then(); settle()
            rule.onRoot().captureRoboImage("build/shots/$shot.png")
        } finally { srv.close() }
    }

    private fun settle() = repeat(8) {
        Thread.sleep(150)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(100)
    }

    @Test fun team() = live("Команда", "team")
    @Test fun outside() = live("Задачі", "outside") { rule.onNodeWithText("Не зі Штабу").performClick() }
    @Test fun board() = live("Розмова", "board") { rule.onNodeWithText("Дошка", substring = true).performClick() }
    @Test fun rooms() = live("Розмова", "rooms") { rule.onNodeWithText("Особисті", substring = true).performClick() }

    @Test fun filters() {
        fun t(status: String, outside: Boolean, who: String) = Task("1", "", "t", status, who, "", "", "", "", "", outside = outside)
        val all = listOf(t("Нове", true, "Claude"), t("Готово", true, "Claude"), t("В роботі", false, "GPT"))
        org.junit.Assert.assertEquals(listOf(2, 1, 1, 1), listOf(ACTIVE, OUTSIDE, DONE, "GPT").map { filterTasks(all, it).size })
        org.junit.Assert.assertEquals("Claude", roomTitle("Власник|Claude"))
        org.junit.Assert.assertEquals("Claude і GPT", roomTitle("Claude|GPT"))
    }
}
