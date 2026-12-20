package app.kadr

import android.content.Intent
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List

@Composable fun Editor(vm:StudioModel,e:Episode,exit:()->Unit) {
    var apply by remember { mutableStateOf<Ticket?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var quick by remember { mutableStateOf<Brief?>(null) }
    val new=e.rev==0L
    val focused=WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current)>0
    val focus=androidx.compose.ui.platform.LocalFocusManager.current
    val holder=rememberSaveableStateHolder()
    androidx.activity.compose.BackHandler(!new && vm.section==0 && vm.group!=null && !vm.busy) {
        vm.group=null
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton({ if(!new && vm.section==0 && vm.group!=null) vm.group=null else exit() },enabled=!vm.busy){
                Icon(Icons.AutoMirrored.Filled.ArrowBack,"Назад")
            }
            if(vm.notice.isNotEmpty()) StatusLine(vm.notice,Modifier.weight(1f))
            else Text(when {
                new -> "Нова серія"
                vm.section==0 && vm.group!=null -> vm.group!!.label
                else -> e.title
            },Modifier.weight(1f),fontSize=20.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(!new && vm.group==null && vm.section==0) IconButton({deleting=true},enabled=!vm.busy){ Icon(Icons.Default.Delete,"Видалити серію",tint=Dim) }
        }
        Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
            if(!new && !focused) {
                Choices(listOf("Картка","Перевірка","Завдання ШІ"),vm.section,!vm.busy) {
                    if(it==0) vm.group=null
                    vm.section=it
                }
            }
            val key=when {
                new -> "start"
                vm.section==0 -> vm.group?.name ?: "card"
                vm.section==2 && vm.brief==null -> "inbox"
                else -> vm.section.toString()
            }
            holder.SaveableStateProvider(key) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical=16.dp),
                    verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    when {
                        new -> Create(vm)
                        vm.section==1 -> Review(vm,e)
                        vm.section==2 -> Orders(vm,e)
                        vm.group!=null -> Materials(vm,vm.group!!)
                        else -> Overview(vm,e)
                    }
                }
            }
            if(vm.dirty) {
                Action(when {
                    new && vm.brief!=null -> "Підготувати завдання"
                    new -> "Створити серію"
                    else -> "Зберегти зміни"
                },if(new) Icons.Default.Add else Icons.Default.Check,!vm.busy && vm.draft.title.isNotBlank()) {
                    focus.clearFocus()
                    vm.commit()
                }
                Spacer(Modifier.height(12.dp))
            } else if(vm.section==0 && !focused) {
                val hasTask=vm.studio.tickets.any { it.episodeId==e.id }
                val response=vm.studio.response(e.id)
                when {
                    vm.group!=null -> Secondary("До картки",!vm.busy) { vm.group=null }
                    response!=null -> Action("Застосувати відповідь",Icons.Default.CheckCircle,!vm.busy) {apply=response}
                    !hasTask -> Action("Попросити сценарій",Icons.Default.Edit,!vm.busy && vm.sending!=e.id) {
                        if(vm.connected && vm.notion) quick=Brief(Template.SCRIPT,45,"Claude")
                        else { vm.brief=Brief(Template.SCRIPT,45,"Claude");vm.section=2 }
                    }
                    else -> Action("До перевірки",Icons.Default.CheckCircle,!vm.busy) { vm.section=1 }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
    apply?.let { ApplyReply(vm,e,it) {apply=null} }
    quick?.let { b -> QuickScript(vm,e,b,{quick=null}) { quick=it } }
    if(deleting) Ask("Видалити серію?","Картку, її журнал і локальні зв’язки із завданнями буде видалено. Файли й завдання в Штабі залишаться.","Видалити",{deleting=false},true) {
        deleting=false;vm.remove()
    }
}

@Composable private fun Basics(vm:StudioModel) {
    val d=vm.draft
    Field(d.title,"Назва серії (обов’язково)",enabled=!vm.busy,placeholder="Наприклад, The Little Rain Cloud") { vm.edit(d.copy(title=it)) }
    if(d.title.isBlank()) Hint("Без назви серію не створити.",Gold)
    Subhead("Канал")
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Channel.entries.forEach { channel ->
            val selected=d.channel==channel
            val color=if(selected) Gold else Edge
            Column(Modifier.weight(1f).fillMaxHeight().clip(Narrow).background(CardBg).border(if(selected) 2.dp else 1.dp,color,Narrow)
                .selectable(selected,!vm.busy,androidx.compose.ui.semantics.Role.RadioButton) {vm.edit(d.copy(channel=channel))}) {
                Box {
                    Viewfinder(Modifier.fillMaxWidth().height(80.dp),channel==Channel.PIP)
                    if(selected) Icon(Icons.Default.CheckCircle,null,Modifier.align(Alignment.TopEnd).padding(8.dp)
                        .background(Night,androidx.compose.foundation.shape.CircleShape),tint=Gold)
                }
                Text(channel.label,Modifier.padding(horizontal=13.dp,vertical=11.dp),fontWeight=FontWeight.SemiBold,
                    color=if(selected) MainText else Dim,fontSize=16.sp)
            }
        }
    }
}

@Composable private fun Create(vm:StudioModel) {
    Basics(vm)
    Spacer(Modifier.height(1.dp))
    val kind=rememberSaveable { vm.brief?.template ?: Template.SCRIPT }
    Row(Modifier.fillMaxWidth().clip(Rounded).background(CardBg)
        .toggleable(vm.brief!=null,!vm.busy,androidx.compose.ui.semantics.Role.Switch) {
            vm.brief=if(it) Brief(kind) else null
        }.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(if(vm.brief==null) "${kind.label} зі ШІ" else "${kind.label} · Штаб",fontWeight=FontWeight.SemiBold,fontSize=17.sp)
            Hint(if(vm.brief==null) "Підготувати запит разом із карткою" else "Спочатку збережемо серію. Ви зможете змінити запит перед відправленням.")
        }
        Switch(checked=vm.brief!=null,onCheckedChange=null,enabled=!vm.busy)
    }
    if(vm.draft.notes.isNotBlank() || vm.draft.description.isNotBlank() || vm.draft.count>1)
        Hint("У чернетці є додаткові матеріали. Вони залишаться в картці після збереження.",Mint)
}

@Composable private fun Overview(vm:StudioModel,e:Episode) {
    val d=vm.draft
    Row(Modifier.fillMaxWidth().padding(vertical=2.dp),horizontalArrangement=Arrangement.spacedBy(14.dp),verticalAlignment=Alignment.CenterVertically) {
        Thumb(vm,d.cover,Modifier.width(coverWidth()).heightIn(min=96.dp).then(if(d.cover.present) Modifier.height(96.dp) else Modifier),d.channel)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Label(d.channel.label,d.channel.color)
            Badge(e.stage.label,e.stage.color)
            Hint("Матеріали · ${d.count}/6")
        }
    }
    vm.studio.artifacts.filter {it.episodeId==e.id}.forEach { a ->
        var expanded by rememberSaveable(a.id) { mutableStateOf(false) }
        Panel {
            TextButton({expanded=!expanded}) {
                Text((Template.entries.find { it.name==a.kind }?.label ?: "Матеріал")+" · "+if(expanded) "Згорнути" else "Відкрити")
            }
            if(expanded) SelectionContainer { Text(a.text) }
        }
    }
    val ticket=vm.studio.tickets.firstOrNull { it.episodeId==e.id }
    if(ticket!=null) {
        Row(Modifier.fillMaxWidth().clip(Narrow).background(Mint.copy(alpha=.09f)).clickable(!vm.busy) { vm.section=2 }
            .padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.MailOutline,null,tint=Mint)
            Column(Modifier.weight(1f)) {
                Label(if(ticket.result.isBlank()) if(ticket.pending) "Очікуємо підтвердження" else "Штаб · ${ticket.status}" else "Є відповідь від ${ticket.agent}",Mint)
                Text(ticket.title,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint=Mint)
        }
        if(ticket.result.isNotBlank()) Panel {
            var full by rememberSaveable(ticket.id) { mutableStateOf(false) }
            Label("Відповідь · ${ticket.agent}",Mint)
            SelectionContainer { Text(ticket.result,fontSize=15.sp,lineHeight=22.sp,
                maxLines=if(full) Int.MAX_VALUE else 8,overflow=TextOverflow.Ellipsis) }
            TextButton({full=!full}) { Text(if(full) "Згорнути" else "Показати все") }
        }
    }
    Column(Modifier.fillMaxWidth().clip(Rounded).background(CardBg)) {
        Group.entries.forEachIndexed { index,g ->
            val (icon,subtitle) = when(g) {
                Group.INFO -> Icons.Default.Edit to d.title
                Group.MEDIA -> Icons.Default.PlayArrow to when {
                    d.video.present && d.cover.present -> "Обидва файли додано"
                    d.video.present -> "Додати обкладинку"
                    d.cover.present -> "Додати відео"
                    else -> "Вибрати файли з телефона"
                }
                Group.TEXT -> Icons.AutoMirrored.Filled.List to when {
                    d.description.isBlank() -> "Додати опис"
                    !d.requirements[2].second -> "Додати теги"
                    else -> d.description
                }
                Group.RIGHTS -> (if(d.rights.isBlank()) Icons.Default.Info else Icons.Default.CheckCircle) to d.rights.ifBlank { "Вказати джерела матеріалів" }
                Group.NOTES -> Icons.Default.Lock to if(d.notes.isBlank()) "Тільки на телефоні" else "Нотатку збережено в картці"
            }
            if(index>0) HorizontalDivider(Modifier.padding(start=60.dp),color=Edge)
            Row(Modifier.fillMaxWidth().clickable(!vm.busy) { vm.goTo(g) }.padding(horizontal=15.dp,vertical=13.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                Icon(icon,null,tint=if(g==Group.NOTES) Dim else Gold)
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(g.label,fontWeight=FontWeight.Medium)
                    Text(subtitle,color=Dim,fontSize=14.sp,maxLines=if(androidx.compose.ui.platform.LocalDensity.current.fontScale>1.5f) 3 else 1,overflow=TextOverflow.Ellipsis)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint=Dim)
            }
        }
    }
    if(d.publishedUrl.isNotEmpty()) ExternalLink(vm,d)
}

@Composable private fun Materials(vm:StudioModel,group:Group) {
    val d=vm.draft
    val enabled=!vm.busy
    if(vm.dirty && d.copy(notes=vm.base?.notes.orEmpty())!=vm.base && d.stage in listOf(Stage.APPROVED,Stage.PUBLISHED,Stage.READY)) {
        Hint("Після збереження матеріали потрібно перевірити знову.",Gold)
    }
    when(group) {
        Group.INFO -> Basics(vm)
        Group.MEDIA -> {
            FileCard(vm,true,d.video)
            FileCard(vm,false,d.cover)
            Hint("Кадр читає оригінали на телефоні. Відкріплення залишає файли на місці.")
        }
        Group.TEXT -> {
            Field(d.description,"Опис",10000,4,enabled) { vm.edit(d.copy(description=it)) }
            Field(d.tags,"Теги через кому",1800,2,enabled) { vm.edit(d.copy(tags=it)) }
            if(!vm.dirty) Secondary("Підготувати опис у Штабі",enabled) {
                if(vm.brief?.edited==true) vm.problem="У Штабі є відредаговане завдання. Змініть шаблон там."
                else { vm.brief=Brief(Template.META);vm.section=2 }
            }
        }
        Group.RIGHTS -> {
            Hint("Вкажіть, звідки відео, музика й обкладинка та які маєте дозволи.")
            Field(d.rights,"Права та джерела",5000,4,enabled) { vm.edit(d.copy(rights=it)) }
        }
        Group.NOTES -> {
            Hint("Цей текст є в резервній копії карток. До Штабу він не передається.")
            Field(d.notes,"Приватні примітки",5000,5,enabled) { vm.edit(d.copy(notes=it)) }
        }
    }
}

@Composable private fun FileCard(vm:StudioModel,video:Boolean,file:Clip) {
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) vm.attach(uri,video)
    }
    var watching by rememberSaveable(file.uri) { mutableStateOf(false) }
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            if(!video && file.present) Thumb(vm,file,Modifier.size(74.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(if(video) "Відео" else "Обкладинка",fontWeight=FontWeight.Bold)
                if(file.present) {
                    Text(file.name,maxLines=2,overflow=TextOverflow.Ellipsis,color=Dim,fontSize=14.sp)
                    if(file.size>0) Hint(String.format(Locale.getDefault(),"%.1f МБ",file.size/1048576.0))
                } else Hint(if(video) "Оригінал без копіювання" else "Виберіть зображення")
            }
            if(file.present) IconButton({ vm.edit(if(video) vm.draft.copy(video=Clip()) else vm.draft.copy(cover=Clip())) },enabled=!vm.busy) {
                Icon(Icons.Default.Close,"Відкріпити файл",tint=Rose)
            }
        }
        if(file.present && video) Action("Дивитися",Icons.Default.PlayArrow,!vm.busy) { watching=true }
        Secondary(if(file.present) "Замінити" else if(video) "Обрати відео" else "Обрати обкладинку",!vm.busy) {
            picker.launch(arrayOf(if(video) "video/*" else "image/*"))
        }
    }
    if(watching) Dialog(onDismissRequest={watching=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        var failed by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),contentAlignment=Alignment.Center) {
            if(failed) Hint("Не вдалося відкрити відео. Перевірте файл або формат.",Rose)
            else {
                val context=LocalContext.current
                val player=remember(file.uri) { ExoPlayer.Builder(context.applicationContext).build() }
                var play by rememberSaveable(file.uri) { mutableStateOf(true) }
                var position by rememberSaveable(file.uri) { mutableLongStateOf(0L) }
                val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                DisposableEffect(player,lifecycle) {
                    val listener=object:Player.Listener {
                        override fun onPlayerError(error:PlaybackException) { failed=true }
                    }
                    val observer=androidx.lifecycle.LifecycleEventObserver { _,event ->
                        if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                            position=player.currentPosition;play=player.playWhenReady;player.pause()
                        }
                        if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME) player.playWhenReady=play
                    }
                    player.addListener(listener)
                    player.setMediaItem(MediaItem.fromUri(Uri.parse(file.uri)),position)
                    player.prepare();player.playWhenReady=play
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer);player.removeListener(listener);player.release() }
                }
                LaunchedEffect(player) {
                    while(true) {kotlinx.coroutines.delay(500);position=player.currentPosition}
                }
                AndroidView(factory={ PlayerView(it).apply { this.player=player } },
                    modifier=Modifier.fillMaxSize(),onRelease={it.player=null})
            }
            IconButton({watching=false},Modifier.align(Alignment.TopEnd)) { Icon(Icons.Default.Close,"Закрити відео",tint=Color.White) }
        }
    }
}

@Composable private fun ExternalLink(vm:StudioModel,e:Episode) {
    val context=LocalContext.current
    Secondary(if(e.stage==Stage.PUBLISHED) "Відкрити публікацію" else "Попередня публікація") {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(e.publishedUrl))) }
            .onFailure { vm.problem="Не вдалося відкрити посилання" }
    }
}

@Composable private fun Review(vm:StudioModel,e:Episode) {
    if(vm.dirty) { Hint("Збережіть матеріали перед перевіркою.",Gold);return }
    var checks by rememberSaveable(e.rev) {mutableIntStateOf(e.checks)}
    var approve by remember { mutableStateOf(false) }
    var publish by remember { mutableStateOf(false) }
    var url by rememberSaveable { mutableStateOf("") }
    var issue by rememberSaveable { mutableStateOf("") }
    var showIssue by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var move by remember { mutableStateOf<Stage?>(null) }
    Panel {
        Label("Наступний крок",Gold)
        Badge(e.stage.label,e.stage.color)
        if(e.stage in manualStages && e.count==6) Hint("Усі матеріали додано. Перегляньте три пункти нижче.")
        if(e.count<6) {
            Hint("Заповнено ${e.count} із 6. Натисніть відсутній пункт, щоб додати його.")
        }
        if(e.count==6 && e.stage!=Stage.APPROVED && e.stage!=Stage.PUBLISHED) {
            Action("Перевірити й підтвердити",Icons.Default.CheckCircle,!vm.busy) { approve=true }
        }
        if(e.stage==Stage.APPROVED) {
            Hint("Опублікуйте відео самостійно та вставте посилання. Кадр лише збереже запис.")
            Field(url,"HTTPS-посилання",2048,1,!vm.busy) { url=it }
            Action("Записати публікацію",enabled=!vm.busy && validLink(url.trim())) { publish=true }
        }
        if(e.publishedUrl.isNotEmpty()) ExternalLink(vm,e)
    }
    Panel {
        Label("Матеріали")
        e.requirements.forEachIndexed { i,(name,ok) ->
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(!vm.busy) { vm.goTo(groupFor(i)) },
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Icon(if(ok) Icons.Default.CheckCircle else Icons.Default.AddCircle,if(ok) "Додано" else null,Modifier.size(20.dp),tint=if(ok) Mint else Gold)
                Text(name,Modifier.weight(1f))
                if(!ok) Text("Додати",color=Gold,fontSize=14.sp)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint=Dim)
            }
        }
    }
    Panel {
        Label("Ручна перевірка")
        val enabled=!vm.busy && e.stage!=Stage.PUBLISHED && e.stage!=Stage.APPROVED
        reviews.forEachIndexed { index,text ->
            val mask=1 shl index
            Row(Modifier.fillMaxWidth().clip(Narrow).toggleable(checks and mask != 0,enabled,androidx.compose.ui.semantics.Role.Checkbox) { checks=checks xor mask }
                .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Checkbox(checked=checks and mask != 0,onCheckedChange=null,enabled=enabled)
                Text(text)
            }
        }
        if(enabled) Action("Перевірити готовність",Icons.Default.Check,!vm.busy) {
            if(e.count==6 && checks==7) approve=true else vm.commit(Change.Review(checks,false))
        }
    }
    if(e.stage!=Stage.PUBLISHED) Box {
        Secondary("Перемістити на етап",!vm.busy) { menu=true }
        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
            manualStages.filter { it!=e.stage }.forEach { s ->
                DropdownMenuItem(text={Text(s.label)},onClick={menu=false;move=s})
            }
        }
    }
    if(!showIssue) Secondary("Додати зауваження",!vm.busy) { showIssue=true }
    else {
        Field(issue,"Зауваження",2000,3,!vm.busy) { issue=it }
        Action("Записати в журнал",enabled=issue.isNotBlank() && !vm.busy) {vm.commit(Change.Issue(issue)) {showIssue=false;issue=""}}
    }
    if(approve) Ask("Підтвердити готовність?","Підтверджую, що перевірив усі три пункти для «${e.title}»\n\n"+reviews.joinToString("\n") { "• $it" }+"\n\nВідео залишиться на телефоні.","Підтвердити все",{approve=false}) {
        approve=false;vm.commit(Change.Review(7,true))
    }
    if(publish) Ask("Записати публікацію?","Ви вже опублікували цю серію за посиланням\n$url","Записати",{publish=false}) {
        publish=false;vm.commit(Change.Published(url))
    }
    move?.let { s -> Ask("Змінити етап?","Новий етап «${s.label}». Чинне підтвердження буде скасовано.","Змінити",{move=null}) {
        move=null;vm.commit(Change.Move(s))
    } }
}

@Composable private fun QuickScript(vm:StudioModel,e:Episode,b:Brief,close:()->Unit,change:(Brief)->Unit) {
    val order=b.render(e)
    AlertDialog(onDismissRequest=close,containerColor=CardBg,
        title={Text("Попросити сценарій?")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Label("Хто напише")
            OptionGrid(listOf("Claude","GPT"),listOf("Claude","GPT").indexOf(b.executor),!vm.busy) { change(b.copy(executor=listOf("Claude","GPT")[it])) }
            Label("Тривалість")
            Choices(durations.map { "$it с" },durations.indexOf(b.seconds),!vm.busy) { change(b.copy(seconds=durations[it])) }
            if(e.description.isBlank()) Hint("Порада: додай «Опис» у картці (наприклад, «будую дах»), щоб ШІ знав, про що відео.",Gold)
            else Hint("Опис серії піде в завдання. Відео й обкладинка залишаться на телефоні.")
        }},
        confirmButton={ TextButton({ close();vm.brief=b;vm.send(order) },enabled=!vm.busy && vm.sending!=e.id) { Text("Передати") } },
        dismissButton={ TextButton(close) { Text("Скасувати") } })
}
