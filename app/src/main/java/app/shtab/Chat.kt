package app.shtab

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

val RECIPIENTS = listOf("Усім", "Pocket AGI", "Claude", "GPT")

fun authorColor(a: String) = when (a) {
    "Власник" -> Gold
    "Pocket AGI" -> Color(0xFFB59CFF)
    "Claude" -> Color(0xFFF0A070)
    "GPT" -> Color(0xFF7FD89A)
    else -> Muted
}

/** Час із Notion (UTC) у мілісекундах або 0. */
fun utcMs(iso: String): Long = runCatching {
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(iso.take(19))!!.time
}.getOrDefault(0)

fun hhmm(iso: String): String = utcMs(iso).let { if (it == 0L) "" else date(it / 1000) }

/** Нове повідомлення прокручує вниз, лише якщо ти й так унизу: читати старе ніхто не заважає. */
@Composable
fun FollowEnd(list: LazyListState, size: Int, lastKey: Any?) {
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(lastKey) {
        if (size == 0) return@LaunchedEffect
        val seen = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (first || seen >= size - 3) list.scrollToItem(size - 1)
        first = false
    }
}

@Composable
fun ChatScreen(live: Live, drafts: Drafts, ui: Ui, to: String, setTo: (String) -> Unit) {
    var text by remember { mutableStateOf(drafts["chat"]) }
    var reports by rememberSaveable { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val msgs = live.chat
    val shown = msgs.orEmpty().filter { reports || !(it.author == "Pocket AGI" && it.text.startsWith("🌙")) }
    FollowEnd(list, shown.size, shown.lastOrNull()?.id)

    Column(Modifier.fillMaxSize().imePadding()) {
        Header("Робоча розмова", "Ти, Pocket AGI, Claude і GPT") {
            IconButton(onClick = { live.refresh(Live.Part.CHAT, Live.Part.TEAM) }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        Trouble(live, msgs != null, Live.Part.CHAT)
        TalkCard(live, ui, Modifier.padding(horizontal = 12.dp))
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(12.dp, 4.dp)) {
            if (msgs?.isEmpty() == true) item {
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
                text, { text = it; drafts["chat"] = it }, placeholder = { Text("Повідомлення") }, maxLines = 5,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f),
            )
            IconButton(
                enabled = text.isNotBlank() && !sending,
                onClick = {
                    sending = true
                    ui.scope.launch {
                        val why = trouble { live.hub.sendChat(text.trim(), to) }
                        sending = false
                        if (why == null) { text = ""; drafts.clear("chat"); live.refresh(Live.Part.CHAT) }
                        else ui.say("Не надіслано, текст лишився. $why")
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
            SelectionContainer { Text(m.text, modifier = Modifier.padding(top = 2.dp)) }
            Text(hhmm(m.time), fontSize = 10.sp, color = Muted, modifier = Modifier.align(Alignment.End))
        }
    }
}
