package app.shtab

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.File

/** Куди веде сповіщення: вкладка й, якщо є, конкретна задача. */
data class Go(val tab: Tab? = null, val task: String = "", val at: Long = 0)

class MainActivity : ComponentActivity() {
    // «Кадр» (вкладка «Відео») живе тут же: його серії, журнал і чернетки зберігаються в «Штабі».
    private val studio: app.kadr.StudioModel by viewModels()
    private val go = mutableStateOf(Go())

    override fun onStop() {
        visible = false
        studio.saveDraft()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        visible = true
        studio.foreground()
    }

    private fun route(source: Intent?) {
        if (source?.action == app.kadr.StatusSync.OPEN) { // сповіщення «Кадру» відкриває потрібну серію
            source.getStringExtra("episode")?.let(studio::openFromNotice)
            source.removeExtra("episode")
            go.value = Go(Tab.VIDEO, at = SystemClock.elapsedRealtime())
        } else source?.getStringExtra(Alerts.TAB)?.let { name ->
            go.value = Go(Tab.entries.find { it.name == name }, source.getStringExtra(Alerts.TASK).orEmpty(), SystemClock.elapsedRealtime())
            source.removeExtra(Alerts.TAB)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Alerts.schedule(this)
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
        setContent { MaterialTheme(colorScheme = Colors) { App(hub, bridge, studio, go.value) } }
    }

    companion object {
        /** Поки «Штаб» на екрані, нове видно в ньому самому — сповіщення не потрібне. */
        @Volatile var visible = false
    }
}

enum class Tab(val label: String) {
    TEAM("Команда"), TASKS("Задачі"), CHAT("Розмова"), INBOX("Від мене"), MORE("Ще"),
    VIDEO("Відео"), AGI("Pocket AGI"), FILES("Файли"), ACCESS("Доступи"), SETTINGS("Налаштування");
    val primary get() = ordinal <= MORE.ordinal
}

fun tabIcon(t: Tab) = when (t) {
    Tab.TEAM -> Pics.team
    Tab.INBOX -> Icons.Filled.Notifications
    Tab.CHAT -> Pics.chat
    Tab.TASKS -> Icons.Filled.List
    Tab.VIDEO -> Icons.Filled.PlayArrow
    Tab.MORE -> Icons.Filled.Menu
    Tab.AGI -> Pics.chip
    Tab.FILES -> Pics.folder
    Tab.ACCESS -> Icons.Filled.Lock
    Tab.SETTINGS -> Icons.Filled.Settings
}

/** «Ще»: рідше потрібні розділи замість восьми іконок без підписів у нижній панелі. */
@Composable
fun MoreScreen(open: (Tab) -> Unit) {
    val hints = mapOf(
        Tab.VIDEO to "Серії, сценарії та монтаж",
        Tab.AGI to "Чи все працює, плани, історія",
        Tab.FILES to "Папка Download/AI на телефоні",
        Tab.ACCESS to "Які ШІ бачать телефон, журнал їхніх дій",
        Tab.SETTINGS to "Спарювання зі Штабом, сповіщення",
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Ще")
        hints.forEach { (t, hint) ->
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp).clickable { open(t) },
                colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Bright),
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
fun App(hub: Hub, bridge: Bridge, studio: app.kadr.StudioModel, go: Go = Go()) {
    val ctx = LocalContext.current
    val live = remember { Live(hub, bridge, File(ctx.filesDir, "live")) }
    val drafts = remember { Drafts(ctx) }
    val seen = remember { Seen(ctx) }
    val crashes = remember { Crashes(ctx) }
    val version = appVersion()
    val scope = rememberCoroutineScope()
    val ui = remember { Ui(scope, SnackbarHostState()) }
    var tab by rememberSaveable { mutableStateOf(if (hub.token.isBlank()) Tab.SETTINGS else Tab.TEAM) }
    var chatTo by rememberSaveable { mutableStateOf("Усім") }
    var taskFilter by rememberSaveable { mutableStateOf(ACTIVE) }
    var openTask by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf<String?>(null) }   // "" — кому, вирішить сама форма
    var showPanel by remember { mutableStateOf(false) }
    val kept = rememberSaveableStateHolder()                              // прокрутка списку чекає, поки відкрито задачу

    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) { live.run { tab } } }
    LaunchedEffect(live.tasks) { live.tasks?.let(seen::sync) }
    LaunchedEffect(go.at) {
        if (go.at == 0L) return@LaunchedEffect
        creating = null; showPanel = false
        openTask = go.task.ifBlank { null }
        go.tab?.let { tab = it }
        live.refresh()
    }

    BackHandler(enabled = !tab.primary) { tab = Tab.MORE }
    if (showPanel) {
        PanelScreen(hub.panelUrl) { showPanel = false; live.refresh(Live.Part.PLANS) }
        return
    }
    Scaffold(
        containerColor = Ink,
        snackbarHost = { SnackbarHost(ui.snack) },
        bottomBar = {
            if (openTask == null && creating == null) NavigationBar(containerColor = Panel) {
                Tab.entries.filter { it.primary }.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t || (t == Tab.MORE && !tab.primary), onClick = { tab = t },
                        alwaysShowLabel = true,
                        icon = {
                            BadgedBox(badge = {
                                val n = when (t) { Tab.INBOX -> live.waiting; Tab.CHAT -> live.unread; else -> 0 }
                                if (n > 0) Badge { Text("$n") }
                            }) { Icon(tabIcon(t), contentDescription = t.label) }
                        },
                        label = { Text(t.label, fontSize = 11.sp, maxLines = 1) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize()) {
            val task = openTask
            val who = creating
            when {
                who != null -> NewTaskScreen(live, drafts, ui, who) { creating = null }
                task != null -> TaskScreen(live, drafts, seen, ui, task,
                    repeat = { old ->
                        drafts.prefill(listOf(old.title, old.body.replace("Створено в додатку «Штаб».", "").trim()).filter { it.isNotBlank() }.joinToString("\n\n"))
                        drafts["new.project"] = old.project
                        openTask = null; creating = old.executor
                    }) { openTask = null }
                else -> kept.SaveableStateProvider(tab.name) {
                    when (tab) {
                        Tab.TEAM -> TeamScreen(live, seen, ui, crashes.last != null,
                            openInbox = { tab = Tab.INBOX }, assign = { creating = it },
                            write = { chatTo = it; tab = Tab.CHAT },
                            openTasks = { taskFilter = it; tab = Tab.TASKS },
                            report = {
                                drafts.prefill("«Штаб» закрився через помилку: знайди й виправ\n\nШтаб $version · Android ${android.os.Build.VERSION.RELEASE} · " +
                                    "${android.os.Build.MODEL}\n${crashes.last}\n\nЩо я робив перед цим: ")
                                crashes.seen(); creating = "Claude"
                            })
                        Tab.TASKS -> TasksScreen(live, seen, ui, taskFilter, { taskFilter = it }, { creating = it }) { openTask = it }
                        Tab.CHAT -> TalkTabs(live, drafts, ui) { ChatScreen(live, drafts, ui, chatTo) { chatTo = it } }
                        Tab.INBOX -> InboxScreen(live, ui, openChat = { tab = Tab.CHAT }, openPanel = { showPanel = true }) { openTask = it }
                        Tab.MORE -> MoreScreen { tab = it }
                        Tab.VIDEO -> MaterialTheme(colorScheme = app.kadr.palette) { app.kadr.Kadr(studio, hub.token) }
                        Tab.AGI -> AgiScreen(live, ui) { showPanel = true }
                        Tab.FILES -> FilesScreen(hub, ui)
                        Tab.ACCESS -> AccessScreen(bridge, ui.snack)
                        Tab.SETTINGS -> SettingsScreen(live, ui) { tab = Tab.TEAM }
                    }
                }
            }
        }
    }
}
