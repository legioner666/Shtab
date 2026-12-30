package app.shtab

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val Gold = Color(0xFFE8C46A)
internal val Ink = Color(0xFF14161C)
internal val Panel = Color(0xFF1E2129)
internal val Muted = Color(0xFF9AA0AC)

internal val Colors = darkColorScheme(
    primary = Gold, onPrimary = Ink, background = Ink, onBackground = Color(0xFFECECEC),
    surface = Panel, onSurface = Color(0xFFECECEC), surfaceVariant = Color(0xFF2A2E38),
    onSurfaceVariant = Muted, secondaryContainer = Color(0xFF3A3424), onSecondaryContainer = Gold,
)

val EXECUTORS = listOf("Pocket AGI", "Claude", "GPT", "Власник")
val PROJECTS = listOf("Pocket AGI", "ACOS", "Відео", "Ігри", "Lirnyk", "Sonic Control")
val PRIORITIES = listOf("Високий", "Середній", "Низький")

fun statusColor(s: String) = when (s) {
    "Готово" -> Color(0xFF6FCF7F)
    "В роботі" -> Color(0xFF6FA8DC)
    "Потрібен власник" -> Color(0xFFF0A24A)
    else -> Muted
}

class MainActivity : ComponentActivity() {
    // «Кадр» (вкладка «Відео») живе тут же: його серії, журнал і чернетки зберігаються в «Штабі».
    private val studio: app.kadr.StudioModel by viewModels()

    override fun onStop() {
        studio.saveDraft()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        studio.foreground()
    }

    /** Сповіщення «Кадру» («Готово: …») відкриває вкладку «Відео» з потрібною серією. */
    private val openVideo = mutableStateOf(0)
    private fun route(source: Intent?) {
        if (source?.action == app.kadr.StatusSync.OPEN) {
            source.getStringExtra("episode")?.let(studio::openFromNotice)
            source.removeExtra("episode")
            openVideo.value++
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        OwnerAlerts.schedule(this)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val permission = android.Manifest.permission.POST_NOTIFICATIONS
            val prefs = getSharedPreferences("alerts", MODE_PRIVATE)
            if (!prefs.getBoolean("asked", false)) {
                prefs.edit().putBoolean("asked", true).apply()
                requestPermissions(arrayOf(permission), 1)
            }
        }
        if (savedInstanceState == null) route(intent)
        val hub = Hub(this)
        val bridge = Bridge(this)
        setContent { MaterialTheme(colorScheme = Colors) { App(hub, bridge, studio, openVideo.value) } }
    }
}

enum class Tab(val label: String) {
    TEAM("Команда"), TASKS("Задачі"), CHAT("Розмова"), INBOX("Від мене"), MORE("Ще"),
    VIDEO("Відео"), AGI("Pocket AGI"), FILES("Файли"), ACCESS("Доступи"), SETTINGS("Налаштування");
    val primary get() = ordinal <= MORE.ordinal
}

fun tabIcon(t: Tab) = when (t) {
    Tab.TEAM -> Icons.Filled.Star
    Tab.INBOX -> Icons.Filled.Notifications
    Tab.CHAT -> Icons.Filled.Face
    Tab.TASKS -> Icons.Filled.List
    Tab.VIDEO -> Icons.Filled.PlayArrow
    Tab.MORE -> Icons.Filled.Menu
    Tab.AGI -> Icons.Filled.Home
    Tab.FILES -> Icons.Filled.Email
    Tab.ACCESS -> Icons.Filled.Lock
    Tab.SETTINGS -> Icons.Filled.Settings
}

/** «Ще»: рідше потрібні розділи замість восьми іконок без підписів у нижній панелі. */
@Composable
fun MoreScreen(open: (Tab) -> Unit) {
    val hints = mapOf(
        Tab.VIDEO to "Серії, сценарії та монтаж",
        Tab.AGI to "Стан системи, панель підтвердження планів",
        Tab.FILES to "Папка Download/AI на телефоні",
        Tab.ACCESS to "Які ШІ бачать телефон, журнал їхніх дій",
        Tab.SETTINGS to "Спарювання зі Штабом, сповіщення",
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Ще")
        hints.forEach { (t, hint) ->
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp).clickable { open(t) },
                colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Color(0xFFECECEC)),
            ) {
                Row(Modifier.padding(16.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(tabIcon(t), null, tint = Gold)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.label, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(hint, color = Muted, fontSize = 13.sp)
                    }
                    Icon(Icons.Filled.KeyboardArrowRight, null, tint = Muted)
                }
            }
        }
    }
}

@Composable
fun App(hub: Hub, bridge: Bridge, studio: app.kadr.StudioModel, openVideo: Int = 0) {
    var tab by rememberSaveable { mutableStateOf(if (hub.token.isBlank()) Tab.SETTINGS else Tab.TEAM) }
    var newFor by remember { mutableStateOf<String?>(null) }
    var chatTo by rememberSaveable { mutableStateOf("Усім") }
    var taskFilter by rememberSaveable { mutableStateOf(ACTIVE) }
    var showPanel by remember { mutableStateOf(false) }
    var inbox by remember { mutableStateOf(0) }
    var unread by remember { mutableStateOf(0) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(openVideo) { if (openVideo > 0) tab = Tab.VIDEO }
    LaunchedEffect(Unit) {
        while (true) {
            inbox = inboxCount(hub, bridge)
            if (hub.token.isNotBlank()) runCatching { unread = hub.rooms().filter { it.mine }.sumOf { it.unread } }
            kotlinx.coroutines.delay(60_000)
        }
    }

    BackHandler(enabled = !tab.primary) { tab = Tab.MORE }
    if (showPanel) {
        PanelScreen(hub.panelUrl) { showPanel = false }
        return
    }
    Scaffold(
        containerColor = Ink,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                Tab.entries.filter { it.primary }.forEach { t ->
                    val selected = tab == t || (t == Tab.MORE && !tab.primary)
                    NavigationBarItem(
                        selected = selected, onClick = { tab = t },
                        alwaysShowLabel = true,
                        icon = {
                            BadgedBox(badge = {
                                val n = when (t) { Tab.INBOX -> inbox; Tab.CHAT -> unread; else -> 0 }
                                if (n > 0) Badge { Text("$n") }
                            }) {
                                Icon(tabIcon(t), contentDescription = t.label)
                            }
                        },
                        label = { Text(t.label, fontSize = 11.sp, maxLines = 1) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.INBOX -> InboxScreen(hub, bridge, snack, openChat = { tab = Tab.CHAT }) { inbox = it }
                Tab.TEAM -> TeamScreen(hub, bridge, snack, inbox,
                    openInbox = { tab = Tab.INBOX },
                    assign = { newFor = it; tab = Tab.TASKS },
                    write = { chatTo = it; tab = Tab.CHAT },
                    openTasks = { taskFilter = it; tab = Tab.TASKS })
                Tab.CHAT -> TalkTabs(hub, snack, unread, { unread = it }) { ChatScreen(hub, snack, chatTo) { chatTo = it } }
                Tab.TASKS -> TasksScreen(hub, snack, taskFilter, { taskFilter = it }, newFor) { newFor = null }
                Tab.MORE -> MoreScreen { tab = it }
                Tab.VIDEO -> MaterialTheme(colorScheme = app.kadr.palette) { app.kadr.Kadr(studio, hub.token) }
                Tab.AGI -> AgiScreen(hub, snack) { showPanel = true }
                Tab.FILES -> FilesScreen(hub, snack)
                Tab.ACCESS -> AccessScreen(bridge, snack)
                Tab.SETTINGS -> SettingsScreen(hub, snack) { tab = Tab.TEAM }
            }
        }
    }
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

// ---------------- Розмова ----------------

val RECIPIENTS = listOf("Усім", "Pocket AGI", "Claude", "GPT")

fun authorColor(a: String) = when (a) {
    "Власник" -> Gold
    "Pocket AGI" -> Color(0xFFB59CFF)
    "Claude" -> Color(0xFFF0A070)
    "GPT" -> Color(0xFF7FD89A)
    else -> Muted
}

fun hhmm(iso: String): String = try {
    val src = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
    SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(src.parse(iso.take(19))!!)
} catch (e: Exception) { "" }

@Composable
fun ChatScreen(hub: Hub, snack: SnackbarHostState, to: String, setTo: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var msgs by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    var reports by rememberSaveable { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()

    suspend fun refresh() {
        error = try {
            val fresh = hub.chat()
            val grew = fresh.size != msgs.size || fresh.lastOrNull()?.id != msgs.lastOrNull()?.id
            msgs = fresh
            if (grew && fresh.isNotEmpty()) list.scrollToItem(fresh.size)
            null
        } catch (e: Exception) { e.message }
    }
    LaunchedEffect(Unit) {
        while (true) { refresh(); kotlinx.coroutines.delay(8000) }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Header("Робоча розмова", "Ти, Pocket AGI, Claude і GPT") {
            IconButton(onClick = { scope.launch { refresh() } }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        error?.let { ErrorBox(it) }
        val shown = if (reports) msgs else msgs.filterNot { it.author == "Pocket AGI" && it.text.startsWith("🌙") }
        TalkCard(hub, snack, Modifier.padding(horizontal = 12.dp))
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(12.dp, 4.dp)) {
            if (msgs.isEmpty() && error == null) item {
                Text("Почни розмову. Pocket AGI відповідає одразу; Claude і GPT — коли відкриєш їхні чати.",
                    color = Muted, modifier = Modifier.padding(8.dp))
            }
            items(shown, key = { it.id }) { m -> Bubble(m) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            RECIPIENTS.forEach { r ->
                FilterChip(to == r, { setTo(r) }, { Text(if (r == "Усім") "Усім" else "→ $r") }, Modifier.padding(end = 6.dp))
            }
            FilterChip(reports, { reports = !reports }, { Text("🌙 звіти") })
        }
        Row(Modifier.fillMaxWidth().padding(12.dp, 0.dp, 8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                text, { text = it }, placeholder = { Text("Повідомлення") }, maxLines = 5,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f),
            )
            IconButton(
                enabled = text.isNotBlank() && !sending,
                onClick = {
                    val t = text.trim(); sending = true
                    scope.launch {
                        try { hub.sendChat(t, to); text = ""; refresh() }
                        catch (e: Exception) { snack.showSnackbar(e.message ?: "Не надіслано") }
                        sending = false
                    }
                },
            ) { Icon(Icons.Filled.Send, "Надіслати", tint = if (text.isNotBlank()) Gold else Muted) }
        }
    }
}

@Composable
fun Bubble(m: ChatMessage) {
    val mine = m.author == "Власник"
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.widthIn(max = 320.dp)
                .background(if (mine) Color(0xFF3A3424) else Panel, RoundedCornerShape(14.dp))
                .padding(12.dp, 8.dp),
        ) {
            Text(
                if (m.to == "Усім") m.author else "${m.author} → ${m.to}",
                color = authorColor(m.author), fontSize = 12.sp, fontWeight = FontWeight.Bold,
            )
            androidx.compose.foundation.text.selection.SelectionContainer { Text(m.text, modifier = Modifier.padding(top = 2.dp)) }
            Text(hhmm(m.time), fontSize = 10.sp, color = Muted, modifier = Modifier.align(Alignment.End))
        }
    }
}

// ---------------- Задачі ----------------

@Composable
fun TasksScreen(
    hub: Hub, snack: SnackbarHostState, filter: String, setFilter: (String) -> Unit, newFor: String?, newDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tasks by remember { mutableStateOf<List<Task>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf<String?>(null) }
    var closing by remember { mutableStateOf<List<Task>?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(newFor) { if (newFor != null) { creating = newFor; newDone() } }
    var opened by remember { mutableStateOf<Task?>(null) }

    fun load() = scope.launch {
        loading = true
        error = try { tasks = hub.tasks(); null } catch (e: Exception) { e.message }
        loading = false
    }
    LaunchedEffect(Unit) { load() }

    Column(Modifier.fillMaxSize()) {
        Header("Задачі", "Ти доручаєш, вони роблять") {
            IconButton(onClick = { load() }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            (listOf(ACTIVE, OUTSIDE) + EXECUTORS + DONE).forEach { f ->
                FilterChip(
                    selected = filter == f, onClick = { setFilter(f) }, label = { Text(f) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        error?.let { ErrorBox(it) }
        val shown = filterTasks(tasks, filter)
        progress?.let { Text(it, color = Gold, fontSize = 13.sp, modifier = Modifier.padding(16.dp, 4.dp)) }
        if (filter == OUTSIDE && shown.isNotEmpty() && progress == null) Row(
            Modifier.fillMaxWidth().padding(12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Ці задачі створив не ти в Штабі, а хтось прямо в Notion.", color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { closing = shown }) { Text("Закрити зайві") }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 88.dp)) {
                if (shown.isEmpty() && !loading && error == null) {
                    item { Text("Тут поки порожньо. Натисни «+», щоб поставити задачу.", color = Muted, modifier = Modifier.padding(8.dp)) }
                }
                items(shown, key = { it.id }) { t -> TaskCard(t) { opened = t } }
            }
            ExtendedFloatingActionButton(
                onClick = { creating = "Pocket AGI" }, containerColor = Gold, contentColor = Ink,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Задача") },
            )
        }
    }

    closing?.let { all ->
        // Позначено лише нові: те, що вже в роботі або чекає рішення, власник додає сам.
        var picked by remember(all) { mutableStateOf(all.filter { it.status == "Нове" }.map { it.id }.toSet()) }
        val batch = all.filter { it.id in picked }
        AlertDialog(
            onDismissRequest = { closing = null }, containerColor = Panel,
            title = { Text("Закрити задачі: ${batch.size}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Отримають статус «Готово». Нічого не видаляється: знайдеш їх у фільтрі «Готово».", color = Muted, fontSize = 13.sp)
                    all.forEach { t ->
                        fun flip() { picked = if (t.id in picked) picked - t.id else picked + t.id }
                        Row(Modifier.fillMaxWidth().clickable { flip() }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(t.id in picked, { flip() })
                            Column {
                                Text(t.title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${t.executor} · ${t.status}", fontSize = 12.sp, color = Muted)
                            }
                        }
                    }
                }
            },
            confirmButton = { Button(enabled = batch.isNotEmpty(), onClick = {
                closing = null
                scope.launch {
                    var ok = 0
                    var fail: String? = null
                    for (t in batch) {
                        progress = "Закриваю ${ok + 1} з ${batch.size}…"
                        try { hub.editTask(t.id, status = "Готово", reply = "Закрито власником: задача не зі Штабу."); ok++ }
                        catch (e: Exception) { fail = e.message; break }
                    }
                    progress = null
                    load()
                    snack.showSnackbar(if (fail == null) "Закрито: $ok" else "Закрито $ok з ${batch.size}. $fail")
                }
            }) { Text("Закрити") } },
            dismissButton = { TextButton({ closing = null }) { Text("Скасувати") } },
        )
    }
    creating?.let { first -> NewTaskDialog(first, tasks.filter { it.status != "Готово" }.map { it.title }, onDismiss = { creating = null }) { title, body, ex, proj, prio ->
        scope.launch {
            try {
                hub.createTask(title, body, ex, proj, prio)
                creating = null
                load()
                snack.showSnackbar("Задачу для $ex створено")
            } catch (e: Exception) {
                creating = null
                snack.showSnackbar(e.message ?: "Помилка")
            }
        }
    } }
    opened?.let { t -> TaskDialog(hub, t) { opened = null; load() } }
}

@Composable
fun TaskCard(t: Task, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(statusColor(t.status), RoundedCornerShape(50)))
                Spacer(Modifier.width(8.dp))
                Text(t.status, fontSize = 12.sp, color = statusColor(t.status))
                Spacer(Modifier.weight(1f))
                Text(t.executor, fontSize = 12.sp, color = Gold)
            }
            Spacer(Modifier.height(6.dp))
            Text(t.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (t.result.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(t.result, fontSize = 13.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val meta = listOf(t.code, t.project, t.priority, if (t.outside) "не зі Штабу" else "").filter { it.isNotBlank() }.joinToString(" · ")
            if (meta.isNotBlank()) Text(meta, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
fun TaskDialog(hub: Hub, t: Task, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var executor by remember(t.id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var reply by rememberSaveable(t.id) { mutableStateOf("") }
    var status by remember(t.id) { mutableStateOf("") }
    var full by remember { mutableStateOf(t) }
    var error by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    LaunchedEffect(t.id) {
        error = try { full = hub.task(t.id); ready = true; null } catch (e: Exception) {
            // Не блокуємо збереження: для запису достатньо ID задачі з картки.
            ready = true; "Не вдалося завантажити задачу: ${e.message ?: "немає зв'язку"}"
        }
    }
    val why = when {
        !ready -> "Завантажую задачу…"
        reply.isBlank() && status.isBlank() && executor.isBlank() -> "Обери статус, виконавця або напиши відповідь"
        else -> null
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() }, containerColor = Panel,
        title = { Text(full.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${full.status} · ${full.executor}", color = statusColor(full.status), fontSize = 13.sp)
                // Помилка й керування — нагорі, щоб їх не ховав довгий результат.
                error?.let { Text("⚠ $it", color = Color(0xFFF07070), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp)) {
                    listOf("Нове", "В роботі", "Потрібен власник", "Готово").forEach { value ->
                        FilterChip(status.ifBlank { full.status } == value,
                            { status = if (value == full.status) "" else value },
                            { Text(value) }, Modifier.padding(end = 4.dp), enabled = ready && !saving)
                    }
                }
                Text("Виконавець", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    EXECUTORS.forEach { value ->
                        FilterChip(executor.ifBlank { full.executor } == value,
                            { executor = if (value == full.executor) "" else value },
                            { Text(value) }, Modifier.padding(end = 4.dp), enabled = ready && !saving)
                    }
                }
                OutlinedTextField(reply, { reply = it }, enabled = ready && !saving, minLines = 2,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    label = { Text("Дописати відповідь або результат") }, modifier = Modifier.fillMaxWidth())
                if (status.isBlank() && reply.isNotBlank() && full.status == "Потрібен власник")
                    Text("Статус лишиться «Потрібен власник», тож картка не зникне з «Від мене». Щоб передати назад виконавцю — обери «В роботі».",
                        fontSize = 12.sp, color = Gold, modifier = Modifier.padding(top = 4.dp))
                why?.let { Text(it, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp)) }
                if (full.result.isNotBlank()) {
                    Text("Результат", color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                    Text(full.result, maxLines = if (showAll) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) "Згорнути" else "Показати все") }
                }
                if (full.body.isNotBlank() && showAll) {
                    Text("Опис", color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                    Text(full.body)
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onDismiss, enabled = !saving) { Text("Закрити") }
                Button(enabled = why == null && !saving,
                    onClick = {
                        saving = true; error = null
                        scope.launch {
                            try {
                                hub.editTask(t.id, status, executor, reply)
                                android.widget.Toast.makeText(ctx,
                                    if (executor.isNotBlank()) "Передано: $executor" else if (status.isNotBlank()) "Збережено: $status" else "Відповідь записано в задачу",
                                    android.widget.Toast.LENGTH_SHORT).show()
                                onDismiss()
                            } catch (e: Exception) {
                                error = "Не збережено: ${e.message ?: "немає зв'язку"}"
                                android.widget.Toast.makeText(ctx, error, android.widget.Toast.LENGTH_LONG).show()
                                saving = false
                            }
                        }
                    }) { Text(if (saving) "Зберігаю…" else "Зберегти") }
            }
        },
        dismissButton = {
            if (full.url.startsWith("http")) TextButton(onClick = {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(full.url)))
            }) { Text("Notion") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTaskDialog(first: String, active: List<String>, onDismiss: () -> Unit, onCreate: (String, String, String, String?, String) -> Unit) {
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var executor by remember { mutableStateOf(first) }
    var project by remember { mutableStateOf<String?>(null) }
    var priority by remember { mutableStateOf("Середній") }
    var sending by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel,
        title = { Text("Нова задача") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    title, { title = it }, label = { Text("Що зробити") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (active.any { it.trim().equals(title.trim(), ignoreCase = true) })
                    Text("Така задача вже є серед активних — у списку їх буде дві.", color = Color(0xFFF0A24A), fontSize = 12.sp)
                OutlinedTextField(
                    body, { body = it }, label = { Text("Деталі (необов'язково)") }, minLines = 3,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Text("Кому", color = Gold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                FlowRow { EXECUTORS.forEach { e -> FilterChip(executor == e, { executor = e }, { Text(e) }, Modifier.padding(end = 6.dp)) } }
                Text(
                    when (executor) {
                        "Pocket AGI" -> "Телефон сформує план — підтвердиш його в панелі."
                        "Claude", "GPT" -> "Візьме в роботу за розкладом або коли відкриєш його чат."
                        else -> "Нагадування для тебе."
                    }, fontSize = 12.sp, color = Muted,
                )
                Text("Проєкт", color = Gold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                FlowRow { PROJECTS.forEach { p -> FilterChip(project == p, { project = if (project == p) null else p }, { Text(p) }, Modifier.padding(end = 6.dp)) } }
                Text("Пріоритет", color = Gold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                FlowRow { PRIORITIES.forEach { p -> FilterChip(priority == p, { priority = p }, { Text(p) }, Modifier.padding(end = 6.dp)) } }
            }
        },
        confirmButton = {
            Button(
                enabled = title.isNotBlank() && !sending,
                onClick = { sending = true; onCreate(title.trim(), body.trim(), executor, project, priority) },
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
            ) { Text(if (sending) "Надсилаю…" else "Створити") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Скасувати") } },
    )
}

// ---------------- Pocket AGI ----------------

@Composable
fun AgiScreen(hub: Hub, snack: SnackbarHostState, openPanel: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var stats by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun load() = scope.launch {
        loading = true
        error = try { val (a, b) = hub.status(); status = a; stats = b; null } catch (e: Exception) { e.message }
        loading = false
    }
    LaunchedEffect(Unit) { load() }
    Column(Modifier.fillMaxSize()) {
        Header("Pocket AGI", "Стан системи на цьому телефоні") {
            IconButton(onClick = { load() }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
            Button(
                onClick = openPanel, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
            ) { Text("Відкрити панель · підтвердити плани") }
            error?.let { ErrorBox(it) }
            if (status.isNotBlank()) MonoCard("Стан", status)
            if (stats.isNotBlank()) MonoCard("Автономність", stats)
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

// ---------------- Файли ----------------

@Composable
fun FilesScreen(hub: Hub, snack: SnackbarHostState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<HubFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun load() = scope.launch {
        loading = true
        error = try { files = hub.files(); null } catch (e: Exception) { e.message }
        loading = false
    }
    LaunchedEffect(Unit) { load() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            try {
                var name = "file"
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0 && c.moveToFirst()) name = c.getString(i)
                }
                val saved = hub.upload(ctx, uri, name)
                snack.showSnackbar("Передано: $saved")
                load()
            } catch (e: Exception) { snack.showSnackbar(e.message ?: "Помилка") }
        }
    }
    fun share(f: HubFile, action: String) = scope.launch {
        try {
            val file = hub.download(f.name, File(ctx.cacheDir, "shared/${f.name}"))
            val uri = FileProvider.getUriForFile(ctx, "app.shtab.files", file)
            val type = ctx.contentResolver.getType(uri) ?: "*/*"
            val intent = if (action == Intent.ACTION_SEND)
                Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            else Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(intent, f.name))
        } catch (e: Exception) { snack.showSnackbar(e.message ?: "Не вдалося відкрити") }
    }
    Column(Modifier.fillMaxSize()) {
        Header("Файли", "Робоча папка Download/AI") {
            IconButton(onClick = { load() }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        error?.let { ErrorBox(it) }
        Box(Modifier.weight(1f)) {
            LazyColumn(contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 88.dp)) {
                items(files, key = { it.name }) { f ->
                    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                                Text(f.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${human(f.size)} · ${date(f.mtime)}", fontSize = 12.sp, color = Muted)
                            }
                            IconButton(onClick = { share(f, Intent.ACTION_VIEW) }) { Icon(Icons.Filled.Search, "Відкрити", tint = Gold) }
                            IconButton(onClick = { share(f, Intent.ACTION_SEND) }) { Icon(Icons.Filled.Share, "Поділитися", tint = Gold) }
                        }
                    }
                }
            }
            ExtendedFloatingActionButton(
                onClick = { picker.launch("*/*") }, containerColor = Gold, contentColor = Ink,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Додати файл") },
            )
        }
    }
}

fun human(b: Long) = when {
    b >= 1_048_576 -> String.format(Locale.US, "%.1f МБ", b / 1_048_576.0)
    b >= 1024 -> "${b / 1024} КБ"
    else -> "$b Б"
}

fun date(sec: Long): String = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(sec * 1000))

// ---------------- Налаштування ----------------

@Composable
fun SettingsScreen(hub: Hub, snack: SnackbarHostState, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf(hub.token) }
    var checking by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Header("Налаштування", "Штаб ${BuildConfigCompat.version}")
        Column(Modifier.padding(16.dp)) {
            Text("Спарювання з Pocket AGI", color = Gold, fontWeight = FontWeight.Bold)
            Text(
                "1. У Termux виконай:  agi hub-pair\n2. Введи показаний код нижче.\n\n" +
                    "Код дає доступ лише цьому додатку на цьому телефоні. Ключ Notion лишається в Termux.",
                fontSize = 13.sp, color = Muted, modifier = Modifier.padding(vertical = 8.dp),
            )
            OutlinedTextField(
                code, { code = it.uppercase() }, label = { Text("Код спарювання") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                enabled = code.isNotBlank() && !checking,
                onClick = {
                    hub.token = code
                    checking = true
                    scope.launch {
                        try {
                            val notion = hub.ping()
                            snack.showSnackbar(if (notion) "З'єднано з Pocket AGI і Notion" else "З'єднано. Notion ще не налаштовано: agi notion-setup")
                            done()
                        } catch (e: Exception) { snack.showSnackbar(e.message ?: "Помилка") }
                        checking = false
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
            ) { Text(if (checking) "Перевіряю…" else "Зберегти й перевірити") }

            Text("Як це працює", color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 24.dp))
            Text(
                "• «Розмова» — спільний чат у Notion; Pocket AGI відповідає одразу, лише словами.\n" +
                    "• Задачі зберігаються в Notion («Завдання ШІ»).\n" +
                    "• Pocket AGI бере свої задачі сам, план підтверджуєш у панелі.\n" +
                    "• Claude і GPT беруть свої задачі, коли ти відкриваєш їхні чати або за розкладом.\n" +
                    "• Файли — це папка Download/AI на телефоні.\n" +
                    "• «Від мене» — усе, що чекає твого рішення: питання ШІ, підтвердження, задачі «Потрібен власник».\n" +
                    "• «Доступи» — які ШІ (Claude, GPT, Gemini) бачать телефон через міст, які папки, і журнал їхніх дій.\n" +
                    "• Додаток працює лише з цим телефоном (127.0.0.1), в інтернет нічого не надсилає.",
                fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

object BuildConfigCompat { const val version = "0.5.0" }

@Composable
fun ErrorBox(msg: String) {
    Card(
        Modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF3A2222)),
    ) { Text(msg, color = Color(0xFFFFB4B4), fontSize = 13.sp, modifier = Modifier.padding(12.dp)) }
}
