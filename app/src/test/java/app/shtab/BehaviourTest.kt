package app.shtab

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Поведінка додатка проти підставних хаба й моста: що саме він надсилає і що лишається після збою. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h890dp-xxhdpi", application = android.app.Application::class)
class BehaviourTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var hubSrv: Fake
    private lateinit var bridgeSrv: Fake

    @Before fun start() {
        hubSrv = Fake().also(Sample::hub); bridgeSrv = Fake().also(Sample::bridge)
        Hub(ctx).apply { port = hubSrv.port; token = "TEST" }
        Bridge(ctx).apply { port = bridgeSrv.port; code = "TEST" }
    }
    @After fun stop() { hubSrv.close(); bridgeSrv.close() }

    private fun app(go: Go = Go()) {
        val (hub, bridge, studio) = Triple(Hub(ctx), Bridge(ctx), app.kadr.StudioModel(ctx))
        rule.setContent { MaterialTheme(colorScheme = Colors) { App(hub, bridge, studio, go) } }
        settle()
    }
    private fun settle(times: Int = 6) = repeat(times) {
        Thread.sleep(120)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(64)
    }
    private fun tap(text: String) { rule.onAllNodesWithText(text, substring = true)[0].performClick(); settle(4) }
    private fun body(r: Fake.Request) = JSONObject(r.body)

    @Test fun failedTaskKeepsTextAndRetryCannotDouble() {
        hubSrv.fail = "POST /api/tasks"
        app(); tap("Задачі"); rule.onNodeWithContentDescription("Нова задача").performClick(); settle(3)
        rule.onNodeWithText("Що зробити").performTextInput("Порівняй канали\nОсь подробиці"); settle(2)
        rule.onNodeWithText("Claude").performClick()
        tap("Створити")
        rule.onNodeWithText("Текст лишився", substring = true).assertExists()
        rule.onNodeWithText("Порівняй канали\nОсь подробиці").assertExists()
        tap("Створити")                                                   // повтор того самого
        val (a, b) = hubSrv.posts("/api/tasks")
        assertEquals("Порівняй канали", body(a).getString("title")); assertEquals("Ось подробиці", body(a).getString("body"))
        assertEquals("Claude", body(a).getString("executor"))
        assertTrue(a.headers["idempotency-key"]!!.length in 8..128); assertEquals(a.headers["idempotency-key"], b.headers["idempotency-key"])
        rule.onNodeWithText("Порівняй канали\nОсь подробиці").performTextInput("!"); settle(2)
        hubSrv.fail = null
        hubSrv.answers["POST /api/tasks"] = Sample.tasks[3]
        tap("Створити")                                                   // текст змінено — це вже інша задача
        assertNotEquals(a.headers["idempotency-key"], hubSrv.posts("/api/tasks")[2].headers["idempotency-key"])
        assertEquals("", Drafts(ctx)["new.text"])
        rule.onNodeWithText("Що зробити").assertDoesNotExist()
        rule.onNodeWithText("Запустити").performClick(); settle(2)         // чат Claude відкривається з готовим проханням
        val chat = shadowOf(ctx as android.app.Application).nextStartedActivity
        assertEquals("com.anthropic.claude", chat.`package`); assertTrue("AGI-TASK-51" in chat.getStringExtra(Intent.EXTRA_TEXT)!!)
    }

    @Test fun answerGoesBackToTheAi() {
        hubSrv.fail = "POST /api/tasks/" + Sample.id(54)
        app(Go(Tab.TASKS, Sample.id(54), 1))
        rule.onNodeWithText("Подивись утримання", substring = true).assertExists()       // опис видно одразу
        rule.onNode(hasSetTextAction()).performTextInput("Лише на нових"); settle(2)
        tap("Відповісти → Claude")
        rule.onNodeWithText("Не збережено", substring = true).assertExists(); rule.onNodeWithText("Лише на нових").assertExists()
        assertEquals("Лише на нових", Drafts(ctx)["reply." + Sample.id(54)])
        hubSrv.fail = null; hubSrv.answers["POST /api/tasks/" + Sample.id(54)] = Sample.tasks[1]
        tap("Відповісти → Claude")
        val sent = body(hubSrv.posts("/api/tasks/" + Sample.id(54)).last())
        assertEquals(listOf("В роботі", "", "Лише на нових"), listOf("status", "executor", "reply").map(sent::getString))
        assertEquals("", Drafts(ctx)["reply." + Sample.id(54)])
        rule.onNodeWithText("Відповісти → Claude").assertDoesNotExist()                  // екран закрито, список на місці
    }

    @Test fun crashBecomesATask() {
        Drafts(ctx)["new.text"] = "недописане"
        app.kadr.Diagnostics.capture(ctx, RuntimeException("обгортка", IllegalStateException("таємний текст")))
        app(); tap("закрився через помилку")
        hubSrv.answers["POST /api/tasks"] = Sample.tasks[3]
        tap("Створити")
        val sent = body(hubSrv.posts("/api/tasks").single())
        assertEquals("Claude", sent.getString("executor")); assertTrue(sent.getString("title").startsWith("«Штаб» закрився"))
        val text = sent.getString("body")
        assertTrue(text, "IllegalStateException · app.shtab.BehaviourTest.crashBecomesATask(" in text && "недописане" in text)
        assertFalse("таємний" in text)                                    // тексти й дані у звіт не йдуть
        rule.onNodeWithText("закрився через помилку", substring = true).assertDoesNotExist()
        assertNull(Crashes(ctx).last)
        app.kadr.Diagnostics.capture(ctx, IllegalStateException()); assertNotNull(Crashes(ctx).last)
        shadowOf(ctx.packageManager).getInternalMutablePackageInfo(ctx.packageName).lastUpdateTime = System.currentTimeMillis() + 1000
        assertNull(Crashes(ctx).last)                                     // падіння старої версії вже не цікаве
    }

    @Test fun taskHandedToOwnerReturnsToItsSender() {
        app(Go(Tab.TASKS, Sample.id(55), 1)); hubSrv.answers["POST /api/tasks/" + Sample.id(55)] = Sample.tasks[2]
        rule.onNode(hasSetTextAction()).performTextInput("Перший"); settle(2)
        tap("Відповісти → Claude")
        val sent = body(hubSrv.posts("/api/tasks/" + Sample.id(55)).single())
        assertEquals(listOf("Нове", "Claude"), listOf("status", "executor").map(sent::getString))
    }

    @Test fun planIsDecidedByHash() {
        app(); hubSrv.answers["POST /api/plans/33"] = """{"id":33,"status":"cancelled"}"""
        tap("Від мене"); rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Що зробить")); settle(2)
        rule.onNodeWithText("1. Помножити: 3, 24.").assertExists()
        rule.onAllNodesWithText("Відхилити").filterToOne(hasAnySibling(hasText("Виконати"))).performClick(); settle(3)
        val sent = body(hubSrv.posts("/api/plans/33").single())
        assertEquals("reject", sent.getString("decision")); assertEquals("a".repeat(64), sent.getString("hash"))
    }

    @Test fun turningOffClaudeAsksFirst() {
        app(); rule.onAllNodes(isToggleable())[1].performClick(); settle(3)              // «Доступ до телефона» у картці Claude
        rule.onNodeWithText("Закрити телефон для Claude?").assertExists()
        assertTrue(bridgeSrv.posts("/admin/agents").isEmpty())
        rule.onNodeWithText("Закрити доступ").performClick(); settle(3)
        assertFalse(body(bridgeSrv.posts("/admin/agents/claude").single()).getBoolean("enabled"))
    }

    @Test fun hiddenAppDoesNotPoll() {
        fun minute(): Int {                                                 // скільки запитів пішло за хвилину
            val before = hubSrv.requests.size + bridgeSrv.requests.size
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
            rule.mainClock.advanceTimeBy(1100); settle(3)
            return hubSrv.requests.size + bridgeSrv.requests.size - before
        }
        app()
        assertTrue(minute() > 0)                                            // на екрані — оновлюється
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED); settle(3)
        assertEquals(0, minute()); assertEquals(0, minute())                // згорнутий — мовчить
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED); settle(3)
        assertTrue(minute() > 0)
    }

    @Test fun lastDataIsShownBeforeTheHubAnswers() {
        app(); rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED); Thread.sleep(200)
        hubSrv.close()
        val live = Live(Hub(ctx), Bridge(ctx), java.io.File(ctx.filesDir, "live"))
        assertEquals(6, live.tasks!!.size); assertEquals(2, live.chat!!.size)
        assertEquals(Net(false, 1798800000L), live.net)                     // час відомий, але тривоги ще немає
    }

    // ---------------- сповіщення ----------------
    private fun work() = runBlocking { TestListenableWorkerBuilder<OwnerAlerts>(ctx).build().doWork() }
    private val shown get() = shadowOf(ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
    private fun title(n: android.app.Notification) = n.extras.getString("android.title").orEmpty()

    @Test fun notifications() {
        MainActivity.visible = false
        work(); assertEquals(0, shown.size)                                 // перший запуск: старе — не новина
        bridgeSrv.answers["/admin/inbox"] = """{"asks":[{"id":"00000000000000a2","author":"GPT","type":"confirm","title":"Реліз","question":"Публікувати?","options":["Так","Ні"],"status":"open"}]}"""
        hubSrv.answers["/api/tasks"] = """{"tasks":[${Sample.task(49, "Опис каналу", "GPT", DONE)},${Sample.task(51, "Серії", "Claude", DONE, "2027-01-01 15:00 (Claude): Чотири серії готові")}]}"""
        work()
        assertEquals(setOf("GPT питає: Реліз", "Готово: Серії"), shown.map(::title).toSet())
        val ask = shown.first { "GPT" in title(it) }
        assertEquals(listOf("Так", "Ні"), ask.actions.map { it.title.toString() })
        assertTrue(ask.actions.all { it.isAuthenticationRequired })          // з заблокованого екрана не відповісти
        work(); assertEquals(2, shown.size)                                 // вдруге про те саме не турбуємо
        val tap = shadowOf(ask.actions[1].actionIntent).savedIntent
        AnswerReceiver().apply { shadowOf(ctx as android.app.Application); }.let { ctx.sendBroadcast(tap) }
        val open = shadowOf(shown.first { "Серії" in title(it) }.contentIntent).savedIntent
        assertEquals("TASKS", open.getStringExtra(Alerts.TAB)); assertEquals(Sample.id(51), open.getStringExtra(Alerts.TASK))
        bridgeSrv.answers["/admin/inbox"] = """{"asks":[]}"""
        work(); assertEquals(listOf("Готово: Серії"), shown.map(::title))     // вирішене зникає саме
    }

    @Test fun protectedActionsHaveNoQuickButtons() {
        MainActivity.visible = false
        bridgeSrv.answers["/admin/approvals"] = """{"pending":[]}"""
        work(); Sample.bridge(bridgeSrv); work()
        val n = shown.single { "дозвіл" in title(it) }
        assertTrue(n.actions.isNullOrEmpty()); assertTrue("Натиснути «Далі»" in n.extras.getCharSequence("android.text").toString())
    }

    @Test fun quickAnswerReachesTheBridge() {
        val i = Intent(ctx, AnswerReceiver::class.java).putExtra("ask", "00000000000000a2").putExtra("answer", "Ні").putExtra("key", "k")
        ctx.registerReceiver(AnswerReceiver(), android.content.IntentFilter("t"), Context.RECEIVER_NOT_EXPORTED)
        ctx.sendBroadcast(Intent(i).setComponent(null).setAction("t").setPackage(ctx.packageName))
        repeat(20) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); if (bridgeSrv.posts("/admin/asks").isEmpty()) Thread.sleep(50) }
        val r = bridgeSrv.posts("/admin/asks/00000000000000a2/answer").single()
        assertEquals("Ні", body(r).getString("answer"))
    }

    // ---------------- правила без екрана ----------------
    @Test fun rules() {
        val n = journal("старий текст\n\n2026-12-30 (Власник): роби Б\n\n2027-01-01 14:30 (Claude): готово\nдругий рядок\n\n2026-12-30 17:47: план")
        assertEquals(listOf("", "Власник", "Claude", ""), n.map { it.author })
        assertEquals(listOf("", "30.12", "01.01 14:30", "30.12 17:47"), n.map { it.time }); assertEquals("готово\nдругий рядок", n[2].text)
        assertEquals(emptyList<Note>(), journal(""))

        assertEquals("Одне речення" to "", splitTask("  Одне речення "))
        assertEquals("Назва" to "рядок 1\n\nрядок 2", splitTask("Назва\nрядок 1\n\nрядок 2"))
        val long = "слово ".repeat(60).trim()
        splitTask(long).let { (t, b) -> assertTrue(t.length <= 200); assertEquals(long, b) }

        fun t(status: String, outside: Boolean, who: String) = Task("$status$who$outside", "", "t", status, who, "", "", "", "", "", outside = outside)
        val all = listOf(t("Нове", true, "Claude"), t(DONE, true, "Claude"), t("В роботі", false, "GPT"))
        assertEquals(listOf(2, 1, 1, 1), listOf(ACTIVE, OUTSIDE, DONE, "GPT").map { filterTasks(all, it).size })
        assertEquals("Claude", roomTitle("Власник|Claude")); assertEquals("Claude і GPT", roomTitle("Claude|GPT"))

        val seen = Seen(ctx); assertEquals(0, seen.fresh(all).size); seen.sync(all); assertEquals(0, seen.fresh(all).size)
        val more = all + t(DONE, false, "GPT"); assertEquals(1, seen.fresh(more).size); seen.add(more.last().id); assertEquals(0, Seen(ctx).fresh(more).size)
        seen.sync(all.take(1) + more.last().copy(status = "В роботі")); assertEquals(1, seen.fresh(more).size)   // переробив — це знову новина

        val h = Health("2.3.0", true, false, false, true, true, true, "", 1_000_000, 1_000_000, 100.0)
        assertTrue(checks(h, 1_000_100).all { it.ok == true })
        assertEquals(listOf("Система", "Модель", "Notion", "Копія пам'яті", "Місце"), checks(h.copy(daemon = false, model = false, notionError = "x", freeGb = 1.0), 1_100_000).filter { it.ok == false }.map { it.name })

        val old = java.io.File(ctx.cacheDir, "shared/old.txt").apply { parentFile!!.mkdirs(); writeText("x"); setLastModified(1000) }
        val now = java.io.File(ctx.cacheDir, "shared/new.txt").apply { writeText("x") }
        sweep(old.parentFile!!); assertFalse(old.exists()); assertTrue(now.exists())
    }
}
