package app.shtab

import android.annotation.SuppressLint
import android.content.Intent
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch

/** Рядок стану: що це, чи працює, і що зробити, якщо ні. */
data class Check(val name: String, val ok: Boolean?, val text: String)

fun checks(h: Health, now: Long = System.currentTimeMillis() / 1000): List<Check> = listOf(
    when {
        h.stopped -> Check("Система", false, "Зупинено вручну. У Termux: agi start")
        !h.daemon -> Check("Система", false, "Демон не працює. У Termux: agi start")
        h.paused -> Check("Система", null, "На паузі — вмикається у «Команді»")
        else -> Check("Система", true, "Працює")
    },
    Check("Модель", h.model, if (h.model) "Відповідає" else "Не відповідає. Демон перезапустить її сам за кілька хвилин"),
    Check("Панель", h.panel, if (h.panel) "Відповідає" else "Не відповідає, плани зараз не підтвердити"),
    when {
        !h.notionKey -> Check("Notion", false, "Немає ключа. У Termux: agi notion-setup")
        h.notionError.isNotBlank() -> Check("Notion", false, h.notionError)
        else -> Check("Notion", true, "Зв'язок є")
    },
    (now - h.coreBackup).let { age -> Check("Копія пам'яті", h.coreBackup > 0 && age < 24 * 3600, agoSec(h.coreBackup)) },
    (now - h.ownBackup).let { age ->
        Check("Копія чатів і рішень", if (h.ownBackup == 0L) null else age < 50 * 3600, if (h.ownBackup == 0L) "Буде сьогодні після 21:00" else agoSec(h.ownBackup))
    },
    Check("Місце", h.freeGb > 5, "${h.freeGb.toInt()} ГБ вільно"),
)

@Composable
fun AgiScreen(live: Live, ui: Ui, openPanel: () -> Unit) {
    val scope = rememberCoroutineScope()
    var health by remember { mutableStateOf<Health?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var raw by remember { mutableStateOf<Pair<String, String>?>(null) }
    var loading by remember { mutableStateOf(false) }
    fun load() = scope.launch { loading = true; error = trouble { health = live.hub.health() }; loading = false }
    LaunchedEffect(Unit) { load() }
    Column(Modifier.fillMaxSize()) {
        Header("Pocket AGI", "Малий ШІ, що живе на цьому телефоні") {
            IconButton(onClick = { load(); live.refresh(Live.Part.PLANS) }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp, 4.dp)) {
            error?.let { ErrorBox(it) }
            live.plans.forEach { p -> PlanCard(p, live, ui, openPanel) }
            health?.let { h ->
                Card(Modifier.fillMaxWidth().padding(bottom = 10.dp), colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Bright)) {
                    Column(Modifier.padding(14.dp, 10.dp)) { checks(h).forEach { CheckRow(it) } }
                }
            }
            OutlinedButton(openPanel, Modifier.fillMaxWidth()) { Text("Відкрити панель: історія та звіти") }
            TextButton({
                if (raw != null) raw = null else scope.launch { loading = true; error = trouble { raw = live.hub.status() }; loading = false }
            }) { Text(if (raw == null) "Технічні подробиці" else "Сховати подробиці") }
            raw?.let { (a, b) -> if (a.isNotBlank()) MonoCard("agi status", a); if (b.isNotBlank()) MonoCard("agi stats", b) }
        }
    }
}

@Composable
private fun CheckRow(c: Check) = Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(10.dp).background(when (c.ok) { true -> Good; false -> Danger; null -> Amber }, RoundedCornerShape(50)))
    Spacer(Modifier.width(10.dp))
    Text(c.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.width(150.dp))
    Text(c.text, color = if (c.ok == false) Color(0xFFFFB4B4) else Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
}

/** План Pocket AGI: кроки людською мовою й рішення власника без переходу в панель. */
@Composable
fun PlanCard(p: Plan, live: Live, ui: Ui, openPanel: () -> Unit) {
    var busy by remember(p.id) { mutableStateOf(false) }
    fun decide(yes: Boolean) {
        busy = true
        ui.scope.launch {
            val why = trouble { live.hub.decidePlan(p, yes) }
            busy = false
            live.refresh(Live.Part.PLANS, Live.Part.TASKS)
            ui.say(why ?: if (yes) "План підтверджено, Pocket AGI працює" else "План відхилено")
        }
    }
    CardBox(Color(0xFFB59CFF)) {
        Text("План Pocket AGI чекає рішення", color = Color(0xFFB59CFF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text("Місія #${p.id}", fontSize = 12.sp, color = Muted)
        Text(p.goal, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        if (p.steps.isNotEmpty()) {
            Text("Що зробить", color = Gold, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            p.steps.forEach { Text(it, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp)) }
            Text("Перевір, чи кроки відповідають задачі: малий інколи помиляється саме в плані.", fontSize = 11.sp, color = Muted,
                modifier = Modifier.padding(top = 4.dp))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (p.hash.isNotBlank()) {
                Button({ decide(true) }, enabled = !busy, colors = goldButton()) { Text(if (busy) "Передаю…" else "Виконати") }
                TextButton({ decide(false) }, enabled = !busy) { Text("Відхилити", color = Danger) }
            }
            TextButton(openPanel) { Text("У панелі") }
        }
    }
}

@Composable
fun MonoCard(title: String, text: String) {
    Card(Modifier.fillMaxWidth().padding(top = 12.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, color = Gold, fontWeight = FontWeight.Bold)
            Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp))
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PanelScreen(url: String, onClose: () -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    BackHandler { if (web?.canGoBack() == true) web?.goBack() else onClose() }
    Column(Modifier.fillMaxSize().background(Ink).systemBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "Назад", tint = Gold) }
            Text("Панель Pocket AGI", color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = { web?.reload() }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        // Лише локальна панель; зовнішні посилання — у браузері
                        override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest): Boolean {
                            val host = req.url.host ?: ""
                            if (host == "127.0.0.1" || host == "localhost") return false
                            view.context.startActivity(Intent(Intent.ACTION_VIEW, req.url))
                            return true
                        }
                    }
                    loadUrl(url)
                    web = this
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
