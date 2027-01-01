package app.shtab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val Gold = Color(0xFFE8C46A)
internal val Ink = Color(0xFF14161C)
internal val Panel = Color(0xFF1E2129)
internal val Muted = Color(0xFF9AA0AC)
internal val Bright = Color(0xFFECECEC)
internal val Good = Color(0xFF6FCF7F)
internal val Amber = Color(0xFFF0A24A)
internal val Danger = Color(0xFFF07070)

internal val Colors = darkColorScheme(
    primary = Gold, onPrimary = Ink, background = Ink, onBackground = Bright,
    surface = Panel, onSurface = Bright, surfaceVariant = Color(0xFF2A2E38),
    onSurfaceVariant = Muted, secondaryContainer = Color(0xFF3A3424), onSecondaryContainer = Gold,
)

/** Дії й повідомлення, що мають пережити екран, з якого їх почали (закриття вікна не скасовує збереження). */
class Ui(val scope: CoroutineScope, val snack: SnackbarHostState) {
    fun say(text: String, action: String? = null, run: () -> Unit = {}) { scope.launch {
        snack.currentSnackbarData?.dismiss()
        val r = snack.showSnackbar(text, action, withDismissAction = action != null,
            duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long)
        if (r == SnackbarResult.ActionPerformed) run()
    } }
}

/** Виконує дію; повертає текст помилки (ціле речення: далі часто йде друге) або null. */
suspend fun trouble(block: suspend () -> Unit): String? = try { block(); null }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { (e.message ?: "Помилка").trim().let { if (it.endsWith('.') || it.endsWith('!') || it.endsWith('…')) it else "$it." } }

/** true, поки екран видно: відповідь, що прийшла запізно, не закриває чужий екран. */
@Composable
internal fun rememberAlive(): () -> Boolean {
    val alive = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) { onDispose { alive[0] = false } }
    return { alive[0] }
}

@Composable
internal fun goldButton() = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)

/** Кілька іконок Material, яких немає в малому наборі (повний набір додав би десятки мегабайтів). */
private fun icon(name: String, path: String): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), fill = SolidColor(Color.White)).build()

object Pics {
    val chat = icon("chat", "M20,2H4C2.9,2 2,2.9 2,4v18l4,-4h14c1.1,0 2,-0.9 2,-2V4C22,2.9 21.1,2 20,2zM6,9h12v2H6V9zM14,14H6v-2h8V14zM18,8H6V6h12V8z")
    val folder = icon("folder", "M10,4H4C2.9,4 2.01,4.9 2.01,6L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8L10,4z")
    val team = icon("team", "M16,11c1.66,0 2.99,-1.34 2.99,-3S17.66,5 16,5c-1.66,0 -3,1.34 -3,3s1.34,3 3,3zM8,11c1.66,0 2.99,-1.34 2.99,-3S9.66,5 8,5C6.34,5 5,6.34 5,8s1.34,3 3,3zM8,13c-2.33,0 -7,1.17 -7,3.5V19h14v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5zM16,13c-0.29,0 -0.62,0.02 -0.97,0.05 1.16,0.84 1.97,1.97 1.97,3.45V19h6v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5z")
    val chip = icon("chip", "M15,9H9v6h6V9zM13,13h-2v-2h2V13zM21,11V9h-2V7c0,-1.1 -0.9,-2 -2,-2h-2V3h-2v2h-2V3H9v2H7C5.9,5 5,5.9 5,7v2H3v2h2v2H3v2h2v2c0,1.1 0.9,2 2,2h2v2h2v-2h2v2h2v-2h2c1.1,0 2,-0.9 2,-2v-2h2v-2h-2v-2H21zM17,17H7V7h10V17z")
    val file = icon("file", "M14,2H6c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6zM13,9V3.5L18.5,9H13z")
}

@Composable
fun Header(title: String, subtitle: String? = null, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 14.dp, 8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Gold)
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = Muted)
        }
        action()
    }
}

@Composable
fun ErrorBox(msg: String) {
    Card(
        Modifier.fillMaxWidth().padding(12.dp, 6.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF3A2222)),
    ) { Text(msg, color = Color(0xFFFFB4B4), fontSize = 13.sp, modifier = Modifier.padding(12.dp)) }
}

/** Помилка, коли показати нічого; тихий рядок, коли є останні відомі дані. */
@Composable
fun Trouble(live: Live, hasData: Boolean, vararg parts: Live.Part) {
    val why = live.error(*parts)
    when {
        why != null && !hasData -> ErrorBox(why)
        why != null -> Quiet("$why${since(live.net.at)}")
        live.net.offline && hasData && live.net.at > 0 && Live.Part.TASKS in parts -> Quiet("Немає зв'язку з Notion${since(live.net.at)}")
    }
}

private fun since(at: Long) = if (at > 0) " · дані станом на ${SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(at * 1000))}" else ""

@Composable
private fun Quiet(text: String) = Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(8.dp).background(Amber, RoundedCornerShape(50)))
    Spacer(Modifier.width(8.dp))
    Text(text, color = Amber, fontSize = 12.sp)
}

fun human(b: Long) = when {
    b >= 1_048_576 -> String.format(Locale.US, "%.1f МБ", b / 1_048_576.0)
    b >= 1024 -> "${b / 1024} КБ"
    else -> "$b Б"
}

fun date(sec: Long): String = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(sec * 1000))

/** «5 хв тому», «3 год тому», далі — дата. */
fun agoSec(sec: Long): String {
    val d = System.currentTimeMillis() / 1000 - sec
    return when {
        sec <= 0 -> "ще не було"
        d < 90 -> "щойно"
        d < 3600 -> "${d / 60} хв тому"
        d < 86400 -> "${d / 3600} год тому"
        else -> date(sec)
    }
}

@Composable
fun appVersion(): String {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?" }
}
