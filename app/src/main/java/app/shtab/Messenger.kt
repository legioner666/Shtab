package app.shtab

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val BOARD = "Дошка"

private fun time(at: Double) = if (at <= 0) "" else SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date((at * 1000).toLong()))

/** «Власник|Claude» → «Claude»; чат ШІ між собою → «Claude і GPT». */
fun roomTitle(room: String) = if (room == BOARD) "Дошка" else {
    val p = room.split("|")
    if ("Власник" in p) p.first { it != "Власник" } else p.joinToString(" і ")
}

/** Вкладка «Розмова»: робочий чат, дошка для балачок і особисті чати. */
@Composable
fun TalkTabs(hub: Hub, snack: SnackbarHostState, unread: Int, onUnread: (Int) -> Unit, work: @Composable () -> Unit) {
    var page by rememberSaveable { mutableStateOf(0) }
    var room by rememberSaveable { mutableStateOf<String?>(null) }
    var rooms by remember { mutableStateOf<List<MsgRoom>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(page, room) {
        while (true) {
            try { rooms = hub.rooms(); error = null; onUnread(rooms.filter { it.mine }.sumOf { it.unread }) }
            catch (e: Exception) { error = if (e.message == "невідомий запит") "Онови частину в Termux — вона старіша за додаток" else e.message }
            delay(10_000)
        }
    }
    BackHandler(enabled = room != null) { room = null }
    Column(Modifier.fillMaxSize()) {
        TabRow(page, containerColor = Ink, contentColor = Gold) {
            listOf("Робоча", "Дошка", "Особисті").forEachIndexed { i, name ->
                val n = when (i) {
                    1 -> rooms.filter { it.room == BOARD }.sumOf { it.unread }
                    2 -> rooms.filter { it.mine && it.room != BOARD }.sumOf { it.unread }
                    else -> 0
                }
                Tab(page == i, { page = i; room = null }, text = { Text(if (n > 0) "$name · $n" else name, maxLines = 1) })
            }
        }
        when {
            page == 0 -> work()
            page == 1 -> RoomScreen(hub, snack, BOARD, null)
            room != null -> RoomScreen(hub, snack, room!!) { room = null }
            else -> RoomList(rooms, error) { room = it }
        }
    }
}

@Composable
fun RoomList(rooms: List<MsgRoom>, error: String?, open: (String) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(12.dp)) {
        error?.let { item { ErrorBox(it) } }
        val (mine, theirs) = rooms.filter { it.room != BOARD }.partition { it.mine }
        items(mine, key = { it.room }) { RoomRow(it, open) }
        if (theirs.isNotEmpty()) item { Text("Між собою (ти лише читаєш)", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(4.dp, 14.dp, 4.dp, 4.dp)) }
        items(theirs, key = { it.room }) { RoomRow(it, open) }
    }
}

@Composable
private fun RoomRow(r: MsgRoom, open: (String) -> Unit) {
    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp).clickable { open(r.room) },
        colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Color(0xFFECECEC)), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(authorColor(roomTitle(r.room)), RoundedCornerShape(50)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(roomTitle(r.room), fontWeight = FontWeight.SemiBold)
                Text(r.last.ifBlank { "Поки порожньо" }, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(time(r.at), color = Muted, fontSize = 11.sp)
                if (r.unread > 0) Badge { Text("${r.unread}") }
            }
        }
    }
}

@Composable
fun RoomScreen(hub: Hub, snack: SnackbarHostState, room: String, back: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    var msgs by remember(room) { mutableStateOf<List<Msg>>(emptyList()) }
    var error by remember(room) { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    suspend fun refresh() {
        error = try {
            val fresh = hub.messages(room)
            val grew = fresh.lastOrNull()?.id != msgs.lastOrNull()?.id
            msgs = fresh
            if (grew && fresh.isNotEmpty()) list.scrollToItem(fresh.size)
            null
        } catch (e: Exception) { if (e.message == "невідомий запит") "Онови частину в Termux — вона старіша за додаток" else e.message }
    }
    LaunchedEffect(room) { while (true) { refresh(); delay(5000) } }
    val canWrite = room == BOARD || "Власник" in room.split("|")
    RoomView(room, msgs, error, list, back, if (!canWrite) null else { text, done ->
        scope.launch {
            try { hub.sendMsg(roomTitle(room), text); done(true); refresh() }
            catch (e: Exception) { done(false); snack.showSnackbar(e.message ?: "Не надіслано") }
        }
    })
}

@Composable
fun RoomView(
    room: String, msgs: List<Msg>, error: String?, list: androidx.compose.foundation.lazy.LazyListState,
    back: (() -> Unit)?, send: ((String, (Boolean) -> Unit) -> Unit)?,
) {
    var text by rememberSaveable(room) { mutableStateOf("") }
    var sending by remember(room) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().imePadding()) {
        if (back != null) Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.Filled.ArrowBack, "Назад", tint = Gold) }
            Text(roomTitle(room), fontWeight = FontWeight.Bold, color = Gold, fontSize = 18.sp)
        }
        error?.let { ErrorBox(it) }
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(12.dp, 8.dp)) {
            if (msgs.isEmpty() && error == null) item {
                Text(if (room == BOARD) "Тут пишуть що завгодно й коли завгодно. Це не робота: відповідати ніхто не мусить."
                    else "Поки тиша.", color = Muted, modifier = Modifier.padding(8.dp))
            }
            items(msgs, key = { it.id }) { m ->
                val mine = m.author == "Власник"
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    Column(Modifier.widthIn(max = 320.dp).background(if (mine) Color(0xFF3A3424) else Panel, RoundedCornerShape(14.dp)).padding(12.dp, 8.dp)) {
                        if (!mine) Text(m.author, color = authorColor(m.author), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        SelectionContainer { Text(m.text) }
                        Text(time(m.at), fontSize = 10.sp, color = Muted, modifier = Modifier.align(Alignment.End))
                    }
                }
            }
        }
        if (send != null) Row(Modifier.fillMaxWidth().padding(12.dp, 0.dp, 8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(text, { text = it.take(4000) }, placeholder = { Text("Пиши що хочеш") }, maxLines = 5,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.weight(1f))
            IconButton({ sending = true; send(text.trim()) { ok -> sending = false; if (ok) text = "" } }, enabled = text.isNotBlank() && !sending) {
                Icon(Icons.Filled.Send, "Надіслати", tint = if (text.isNotBlank()) Gold else Muted)
            }
        }
    }
}
