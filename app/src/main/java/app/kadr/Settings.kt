package app.kadr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight

@Composable private fun Connect(vm:StudioModel) {
    var code by remember { mutableStateOf("") }
    var old by rememberSaveable { mutableStateOf(false) }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if(!allowed) vm.notice="Статуси доступні у Штабі"
    }
    val clipboard=LocalClipboardManager.current
    Panel {
        if(vm.paired) {
            Badge(if(vm.notion) "Штаб і Notion підключено" else "Notion недоступний",if(vm.notion) Mint else Gold)
            Hint(if(!vm.connected) "Запустіть хаб і перевірте зв’язок. Щоб змінити код, спершу від’єднайте Штаб."
                else "Оновлення під час відкриття й у фоні приблизно кожні 15 хвилин.")
            Label(if(vm.legacy) "Сумісність v1 · повтор вимкнено" else "Захищене підключення v2",if(vm.legacy) Gold else Mint)
            Secondary("Перевірити зв’язок",!vm.hubBusy,Icons.Default.Refresh) {vm.ping()}
            if(android.os.Build.VERSION.SDK_INT>=33 && androidx.core.content.ContextCompat.checkSelfPermission(
                androidx.compose.ui.platform.LocalContext.current,android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                TextButton({permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)}) { Text("Дозволити сповіщення") }
            TextButton({vm.disconnect()},enabled=!vm.hubBusy) {Text("Від’єднати",color=Dim)}
        } else {
            Subhead("Підключення до Штабу")
            Hint("1. У Termux виконайте команду")
            Row(Modifier.fillMaxWidth().clip(Narrow).background(Night).padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text("agi hub-pair",Modifier.weight(1f),fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace,
                    color=Mint,fontSize=15.sp)
                TextButton({
                    clipboard.setText(AnnotatedString("agi hub-pair"))
                    vm.notice="Команду скопійовано"
                }) { Text("Копіювати") }
            }
            Hint("2. Введіть отриманий код на цьому телефоні.")
            OutlinedTextField(code,{code=it.trim().take(160)},Modifier.fillMaxWidth(),singleLine=true,
                enabled=!vm.hubBusy,label={Text("Код спарювання")},visualTransformation=PasswordVisualTransformation(),
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),shape=Narrow)
            Row(Modifier.fillMaxWidth().clip(Narrow).clickable(!vm.hubBusy) { old=!old }.heightIn(min=48.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                Checkbox(old,null)
                Text("Старий Штаб (v1)")
            }
            if(old) Hint("v1 передає код локальному хабу відкритим текстом. Повтор після обриву заблоковано.",Gold)
            else Hint("Для захищеного режиму потрібне доповнення Штабу v2 у Termux.")
            Action("Підключити Штаб",Icons.Default.Lock,code.isNotBlank() && !vm.hubBusy) { vm.pair(code,old) {code=""} }
            Hint("Код зберігається зашифрованим на телефоні. Від’єднання стирає його.")
        }
    }
}

@Composable fun HubSettings(vm:StudioModel) {
    var pick by rememberSaveable { mutableStateOf(false) }
    val tickets=vm.studio.tickets
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=18.dp),contentPadding=PaddingValues(vertical=12.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)) {
        item { Title("Штаб") }
        item { Connect(vm) }
        item {
            Action("Нове завдання",Icons.Default.Add,!vm.busy) {
                if(vm.studio.episodes.isEmpty()) vm.newCard(Template.SCRIPT) else pick=true
            }
        }
        item { Subhead("Передані завдання · ${tickets.size}") }
        if(tickets.isEmpty()) item {
            Hint("Тут з’являться відповіді виконавців. До Notion надходить лише погоджений текст і параметри завдання.")
        }
        items(tickets,key={it.id}) { TicketCard(vm,it,true) }
    }
    if(pick) AlertDialog(onDismissRequest={pick=false},containerColor=CardBg,title={ Text("Оберіть серію") },
        text={ LazyColumn(Modifier.fillMaxWidth().heightIn(max=360.dp)) {
            item { TextButton({pick=false;vm.newCard(Template.SCRIPT)}) { Text("+ Нова серія") } }
            items(vm.studio.episodes,key={it.id}) { e ->
                Row(Modifier.fillMaxWidth().clickable { pick=false;vm.open(e,2,Template.SCRIPT) }.padding(vertical=11.dp),
                    horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label(e.channel.label,e.channel.color)
                        Text(e.title,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)
                }
                HorizontalDivider(color=Edge)
            }
        } },confirmButton={TextButton({pick=false}) { Text("Скасувати") }})
}

@Composable private fun TicketCard(vm:StudioModel,t:Ticket,link:Boolean) {
    val clipboard=LocalClipboardManager.current
    var apply by remember {mutableStateOf(false)}
    var dismiss by remember {mutableStateOf(false)}
    if(apply) vm.base?.let { ApplyReply(vm,it,t) {apply=false} }
    if(dismiss) Ask("Ви перевірили Notion?","Закриття прибере локальне очікування. Уже створене завдання залишиться в Notion. Новий запит може створити дублікат.","Закрити запит",{dismiss=false},true) {
        dismiss=false;vm.dismiss(t)
    }
    var full by rememberSaveable(t.id) { mutableStateOf(false) }
    Panel {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(listOf(t.agent,t.code).filter { it.isNotBlank() }.joinToString(" · "),Modifier.weight(1f),color=Dim,fontSize=14.sp)
            Badge(if(t.pending) "Очікування" else t.status,if(t.result.isBlank()) Sky else Mint)
        }
        Subhead(t.title)
        if(t.pending) {
            if(!t.body.isNullOrBlank()) {
                TextButton({full=!full}) {Text(if(full) "Сховати текст" else "Переглянути запит")}
                if(full) SelectionContainer { Text(t.body) }
            }
            if(vm.sending==t.episodeId) Hint("Передаємо до Штабу…")
            else {
                Hint("Немає підтвердження. Перевірте Notion перед новим запитом.",Gold)
                if(!t.legacy && !vm.legacy && vm.notion) Secondary("Повторити той самий запит",!vm.hubBusy) { vm.retry(t) }
                if(t.legacy) Hint("Старий хаб не розрізняє повтори. Щоб уникнути дубля, повтор недоступний.")
                TextButton({dismiss=true},enabled=!vm.hubBusy) {Text("Я перевірив Notion")}
            }
        } else if(t.result.isNotBlank()) {
            if(!link && vm.studio.artifacts.none {it.source==t.id})
                Action("Застосувати відповідь",Icons.Default.CheckCircle,!vm.busy) {apply=true}
            var clipped by remember(t.result) { mutableStateOf(false) }
            SelectionContainer { Text(t.result,color=MainText,fontSize=15.sp,lineHeight=22.sp,
                maxLines=if(full) Int.MAX_VALUE else 5,overflow=TextOverflow.Ellipsis,
                onTextLayout={ if(!full) clipped=it.hasVisualOverflow }) }
            if(clipped || full) TextButton({full=!full}) {Text(if(full) "Згорнути" else "Показати повністю")}
            Secondary("Скопіювати відповідь") {
                clipboard.setText(AnnotatedString(t.result));vm.notice="Відповідь скопійовано"
            }
            if(!link) {
                val card=vm.base
                if(card!=null && !card.notes.contains(t.result)) {
                    val updated=listOf(card.notes,t.result).filter { it.isNotBlank() }.joinToString("\n\n")
                    if(updated.length<=5000) TextButton({
                        vm.edit(card.copy(notes=updated))
                        vm.goTo(Group.NOTES)
                    },enabled=!vm.busy) { Text("Додати до приміток") }
                }
            }
        } else Hint("Відповіді ще немає. Оновіть статус, щоб перевірити її.")
        if(!t.pending && vm.connected && vm.notion) Secondary("Оновити статус",!vm.hubBusy,Icons.Default.Refresh) { vm.updateTicket(t) }
        if(link) TextButton({ vm.studio.episodes.find { it.id==t.episodeId }?.let { vm.inbox(it) } }) { Text("До серії") }
    }
}

@Composable internal fun OptionGrid(labels:List<String>,selected:Int,enabled:Boolean,onClick:(Int)->Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        labels.indices.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                pair.forEach { index ->
                    val active=selected==index
                    val bg=if(active) Gold.copy(alpha=.12f) else CardBg
                    Row(Modifier.weight(1f).fillMaxHeight().heightIn(min=49.dp).clip(Narrow).background(bg)
                        .border(1.dp,if(active) Gold else Edge,Narrow)
                        .selectable(active,enabled,Role.RadioButton) { onClick(index) }
                        .padding(vertical=10.dp,horizontal=10.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.Center) {
                        if(active) {
                            Icon(Icons.Default.Check,null,Modifier.size(17.dp),tint=Gold)
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(labels[index],fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium,
                            color=if(active) Gold else MainText,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable fun Orders(vm:StudioModel,e:Episode) {
    if(vm.dirty) { Hint("Збережіть зміни в серії, щоб підготувати завдання.",Gold);return }
    val tickets=vm.studio.tickets.filter { it.episodeId==e.id }
    val brief=vm.brief
    if(brief==null) {
        if(tickets.isNotEmpty()) TicketCard(vm,tickets.first(),false)
        if(!vm.connected || !vm.notion) Connect(vm)
        if(tickets.none {it.pending}) Secondary(if(vm.hasBrief(e.id)) "Продовжити чернетку" else "Інше завдання",
            !vm.busy && !vm.hubBusy,Icons.Default.Add) { vm.resumeBrief(e.id) }
        tickets.drop(1).forEach { key(it.id) { TicketCard(vm,it,false) } }
        return
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    var review by remember { mutableStateOf<Order?>(null) }
    var replace by remember { mutableStateOf<Brief?>(null) }
    val order=brief.render(e)
    val online=vm.connected && vm.notion
    val enabled=!vm.busy && vm.sending!=e.id
    val clipboard=LocalClipboardManager.current
    fun choose(next:Brief) {
        if(brief.edited) replace=next else { vm.brief=next;editing=false }
    }
    var cancel by remember { mutableStateOf(false) }
    if(tickets.isNotEmpty()) TextButton({ if(brief.edited) cancel=true else vm.brief=null },enabled=enabled) { Text("Повернутися до відповідей") }
    if(cancel) Ask("Відкинути зміни?","Відредагований текст завдання буде втрачено.","Відкинути",{cancel=false},true) {
        cancel=false;vm.brief=null
    }
    Subhead("Що підготувати?")
    OptionGrid(Template.entries.map { it.label },brief.template.ordinal,enabled) { i ->
        if(i!=brief.template.ordinal) choose(Brief(Template.entries[i],brief.seconds,brief.executor))
    }
    if(brief.template.timed) {
        Label("Тривалість відео")
        Choices(durations.map { "$it с" },durations.indexOf(brief.seconds),enabled) { i ->
            if(durations[i]!=brief.seconds) choose(Brief(brief.template,durations[i],brief.executor))
        }
    }
    Label("Виконавець")
    OptionGrid(agents,agents.indexOf(brief.executor),enabled) { vm.brief=brief.copy(executor=agents[it]) }
    if(editing || brief.template==Template.CUSTOM || brief.edited) {
        Field(order.title,"Завдання",enabled=enabled) { vm.brief=brief.copy(heading=it) }
        Field(order.details,"Деталі для виконавця",1800,4,enabled) { vm.brief=brief.copy(details=it) }
        if(e.description.isNotBlank() && !order.details.contains(e.description)) {
            TextButton({
                val body=listOf(order.details,e.description).filter { it.isNotBlank() }.joinToString("\n")
                if(body.length<=1800) vm.brief=brief.copy(details=body)
                else vm.problem="Опис не поміщається. Вставте потрібний уривок у текст завдання."
            },enabled=enabled) {Text("Додати опис серії")}
        }
    } else {
        Row(Modifier.fillMaxWidth().clip(Narrow).background(CardBg).clickable(enabled) {editing=true}
            .padding(14.dp),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Default.Edit,null,tint=Gold)
            Text("Редагувати текст",Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint=Dim)
        }
    }
    Action("Переглянути завдання",Icons.AutoMirrored.Filled.Send,enabled && order.title.isNotBlank() &&
        (brief.template!=Template.CUSTOM || order.details.isNotBlank())) {
        review=order.copy(title=order.title.trim(),details=order.details.trim())
    }
    if(!online) {
        Hint("Текст можна скопіювати з перегляду. Для передавання в Notion підключіть Штаб.")
        Connect(vm)
    } else Hint("Надсилання лише після підтвердження. Відео й обкладинка залишаться на телефоні.")
    replace?.let { next ->
        Ask("Замінити текст?","Новий шаблон замінить ваші правки в завданні. Картка серії збережеться.","Замінити",{replace=null}) {
            replace=null;vm.brief=next;editing=false
        }
    }
    review?.let { item ->
        AlertDialog(onDismissRequest={review=null},containerColor=CardBg,
            title={Text(if(online) "Передати у Штаб?" else "Текст завдання")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Label("${item.executor} · Відео · Середній пріоритет",Gold)
                Subhead(item.title)
                SelectionContainer { Text(item.details.ifEmpty { "Без додаткових деталей" },fontSize=15.sp,lineHeight=22.sp) }
                if(online) Hint("Штаб створить завдання у Notion.")
                TextButton({
                    clipboard.setText(AnnotatedString(item.title+"\n"+item.details))
                    vm.notice="Завдання скопійовано";review=null
                }) {Text("Скопіювати текст")}
            }},
            dismissButton={TextButton({review=null}){Text("Скасувати")}},
            confirmButton={TextButton({
                review=null
                if(online) vm.send(item) else editing=true
            },enabled=enabled && !vm.hubBusy) { Text(if(online) "Передати" else "Редагувати") }})
    }
}

@Composable fun Settings(vm:StudioModel) {
    val diagnostic=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if(uri!=null) vm.diagnostic(uri)
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri!=null) vm.export(uri)
    }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) vm.restore(uri)
    }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=19.dp,vertical=12.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Title("Опції")
        Panel {
            Label("Резервна копія",Gold)
            Text("Картки та журнал",fontSize=19.sp,fontWeight=FontWeight.Bold)
            Hint("Файл JSON містить тексти, включно з приватними примітками, матеріали, посилання й увесь журнал. Збережіть його в надійному місці.")
            Hint("Відео, обкладинки, завдання Штабу й код спарювання в копію не входять.")
            Action("Експортувати",Icons.Default.Create,!vm.busy && vm.studio.episodes.isNotEmpty()) { export.launch("Kadr-${LocalDate.now()}.json") }
            Secondary("Імпортувати копію",!vm.busy) { confirm=true }
        }
        Panel {
            Label("Діагностика",Mint)
            Hint("Останні 20 збоїв без вмісту карток, текстів помилок і кодів доступу.")
            Secondary("Експортувати діагностику",!vm.busy) { diagnostic.launch("Kadr-log.txt") }
        }
        Panel {
            Label("Кадр · 0.3.0",Mint)
            Hint("Серії зберігаються у приватній базі SQLite. Перед видаленням застосунку експортуйте картки. Якщо перемістити оригінал файлу, можливо, доведеться вибрати його знову.")
            Hint("Публікація відео виконується вручну. Вебстудія має окрему бібліотеку.")
        }
    }
    if(confirm) Ask("Імпортувати картки?","Додадуться лише відсутні серії. Для них слід повторно вибрати файли та підтвердити готовність.","Обрати файл",{confirm=false}) {
        confirm=false;restore.launch(arrayOf("application/json","text/plain"))
    }
}

fun Studio.response(id:String)=tickets.firstOrNull { t ->
    t.episodeId==id && t.result.isNotBlank() && artifacts.none { it.source==t.id }
}

@Composable fun ApplyReply(vm:StudioModel,e:Episode,t:Ticket,dismiss:()->Unit) {
    val meta=t.type==Template.META
    val parsed=remember(t.result) {Metadata.parse(t.result)}
    var desc by rememberSaveable(t.id) {mutableStateOf(parsed.description)}
    var tags by rememberSaveable(t.id) {mutableStateOf(parsed.tags)}
    val data=Metadata(desc,tags)
    AlertDialog(onDismissRequest=dismiss,containerColor=CardBg,title={ Text(t.type.label) },
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(meta) {
                Hint("Збереження замінить поля серії й скине попередню перевірку.")
                if(!parsed.valid) { Hint("Перевірте формат відповіді та заповніть поля.",Gold); SelectionContainer { Text(t.result) } }
                Field(desc,"Опис",10000,4) {desc=it}
                Field(tags,"Теги через кому",1800,2) {tags=it}
            } else {
                Hint("Відповідь буде збережено в картці «${e.title}».")
                SelectionContainer { Text(t.result) }
            }
        }},
        dismissButton={TextButton(dismiss){ Text("Скасувати") }},
        confirmButton={TextButton({
            if(meta) vm.applyMeta(e,t,data) else vm.keep(t)
            dismiss()
        },enabled=!vm.busy && (!meta || data.valid)) {Text(if(meta) "Зберегти поля" else "Зберегти в серії")}})
}
