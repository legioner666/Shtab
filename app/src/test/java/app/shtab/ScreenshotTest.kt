package app.shtab

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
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
}
