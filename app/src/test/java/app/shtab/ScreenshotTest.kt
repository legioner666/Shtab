package app.shtab

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Before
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
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var hubSrv: Fake
    private lateinit var bridgeSrv: Fake

    @Before fun start() { hubSrv = Fake().also(Sample::hub); bridgeSrv = Fake().also(Sample::bridge) }
    @After fun stop() { hubSrv.close(); bridgeSrv.close() }

    private fun app(paired: Boolean = true, go: Go = Go()) {
        val hub = Hub(ctx).apply { port = hubSrv.port; if (paired) token = "TEST" }
        val bridge = Bridge(ctx).apply { port = bridgeSrv.port; if (paired) code = "TEST" }
        val studio = app.kadr.StudioModel(ctx)
        rule.setContent { MaterialTheme(colorScheme = Colors) { App(hub, bridge, studio, go) } }
        settle()
    }

    private fun settle(times: Int = 8) = repeat(times) {
        Thread.sleep(120)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(64)
    }

    private fun tap(text: String, n: Int = 0) { rule.onAllNodesWithText(text, substring = true)[n].performClick(); settle(4) }
    private fun shot(name: String) = rule.onAllNodes(isRoot())[0].captureRoboImage("build/shots/$name.png")

    @Test fun team() { app(); shot("team") }
    @Test fun crash() { app.kadr.Diagnostics.capture(ctx, IllegalStateException()); app(); shot("crash"); tap("закрився через помилку"); shot("crash_task") }
    @Test fun more() { app(); tap("Ще"); shot("more") }
    @Test fun video() { app(); tap("Ще"); tap("Відео"); shot("video") }
    @Test fun outside() { app(); tap("Задачі"); tap("Не зі Штабу"); shot("outside") }
    @Test fun tasks() { app(); tap("Задачі"); shot("tasks") }
    @Test fun noPairing() {
        app(paired = false); shot("first_run"); tap("Команда")
        rule.onNodeWithText("ще не спарено", substring = true).assertExists()
        org.junit.Assert.assertTrue(hubSrv.requests.isEmpty())          // без коду нікого не питаємо
    }
    @Test fun task() { app(go = Go(Tab.TASKS, Sample.id(54), 1)); shot("task") }
    @Test fun taskStart() { app(go = Go(Tab.TASKS, Sample.id(51), 1)); rule.onNodeWithText("Запустити в чаті Claude").assertExists(); shot("task_start") }
    @Test fun newTask() { app(); tap("Доручити", 1); rule.onNodeWithText("Що зробити").performTextInput("Порівняй канали\nFulFilms і Pip & Cloud: утримання, CTR, дохід"); settle(2); shot("new_task") }
    @Test fun inbox() { app(); tap("Від мене"); shot("inbox"); rule.onNode(hasScrollToIndexAction()).performScrollToIndex(3); settle(2); shot("inbox_2") }
    @Test fun agi() { app(); tap("Ще"); tap("Pocket AGI"); shot("agi") }
    @Test fun files() { app(); tap("Ще"); tap("Файли"); shot("files") }
    @Test fun access() { app(); tap("Ще"); tap("Доступи"); shot("access") }
    @Test fun settings() { app(); tap("Ще"); tap("Налаштування"); shot("settings") }
    @Test fun chat() { app(); tap("Розмова"); shot("chat") }
    @Test fun board() { app(); tap("Розмова"); tap("Дошка"); shot("board") }
    @Test fun rooms() { app(); tap("Розмова"); tap("Особисті"); shot("rooms") }
    @Test fun offline() {
        hubSrv.answers["/api/tasks"] = hubSrv.answers["/api/tasks"]!!.replace("\"offline\":false", "\"offline\":true")
        app(); tap("Задачі"); shot("offline")
    }
}
