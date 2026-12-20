package app.kadr

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** «Кадр» усередині «Штабу»: вкладка «Відео». Окремого застосунку більше немає. */
@Composable
fun Kadr(vm:StudioModel, hubCode:String="") {
    // Один код спарювання на весь «Штаб»: якщо «Відео» ще не спарене, підключається кодом «Штабу».
    LaunchedEffect(hubCode, vm.loaded, vm.paired) {
        if(hubCode.isNotBlank() && vm.loaded && !vm.paired) vm.pair(hubCode)
    }
    var leave by rememberSaveable { mutableStateOf(false) }
    val current=vm.base
    val exit={
        if(!vm.busy) {
            if(vm.dirty && vm.draft!=current) leave=true else vm.close()
        }
    }
    BackHandler(enabled=current!=null || vm.tab!=0 || vm.busy) {
        if(current!=null) exit() else if(!vm.busy) vm.tab=0
    }
    LaunchedEffect(vm.notice) {
        if(vm.notice.isNotEmpty()) {
            kotlinx.coroutines.delay(2400)
            vm.notice=""
        }
    }
    val holder=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    Scaffold(containerColor=Night,contentWindowInsets=WindowInsets(0,0,0,0),
        bottomBar={
            if(current==null) NavigationBar(containerColor=Bar,tonalElevation=0.dp) {
                val icons=listOf(Icons.Default.Home,Icons.AutoMirrored.Filled.List,Icons.Default.MailOutline,Icons.Default.Settings)
                val names=listOf("Студія","Журнал","Штаб","Опції")
                listOf(0,2,1,3).forEach { i ->
                    NavigationBarItem(selected=vm.tab==i,onClick={ vm.tab=i },enabled=!vm.busy,
                        icon={ Icon(icons[i],null) },alwaysShowLabel=androidx.compose.ui.platform.LocalDensity.current.fontScale<1.6f,label={ Text(names[i],fontSize=12.sp,lineHeight=14.sp,textAlign=androidx.compose.ui.text.style.TextAlign.Center) },
                        colors=NavigationBarItemDefaults.colors(selectedIconColor=Gold,selectedTextColor=Gold,
                            indicatorColor=Gold.copy(alpha=.12f),unselectedIconColor=Dim,unselectedTextColor=Dim))
                }
            }
        }
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(),contentAlignment=Alignment.TopCenter) {
            Column(Modifier.widthIn(max=700.dp).fillMaxSize()) {
                if(current==null) {
                    Row(Modifier.fillMaxWidth().heightIn(min=62.dp).padding(horizontal=19.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
                        Image(painterResource(app.shtab.R.drawable.ic_kadr),null,Modifier.size(34.dp))
                        Spacer(Modifier.width(10.dp))
                        if(vm.notice.isNotEmpty()) StatusLine(vm.notice,Modifier.weight(1f).heightIn(min=48.dp))
                        else Text("Кадр",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=24.sp,letterSpacing=(-.7).sp)
                        if(vm.tab!=2 && vm.notice.isEmpty()) Box(Modifier.widthIn(max=if(androidx.compose.ui.platform.LocalDensity.current.fontScale>1.5f) 139.dp else 178.dp).clip(CircleShape).clickable(enabled=!vm.busy,onClickLabel="Перейти до Штабу") { vm.tab=2 }
                            .heightIn(min=48.dp),contentAlignment=Alignment.Center) {
                            when {
                                vm.connected && vm.notion -> Badge("Штаб на зв’язку",Mint)
                                vm.connected -> Badge("Без Notion",Gold)
                            vm.paired -> Badge("Штаб офлайн",Gold)
                                else -> Badge(if(androidx.compose.ui.platform.LocalDensity.current.fontScale>1.5f) "Офлайн" else "Підключити Штаб",Dim)
                            }
                        }
                    }
                    if(!vm.loaded) {
                        if(!vm.busy) Secondary("Спробувати знову") { vm.load() }
                    } else holder.SaveableStateProvider(vm.tab) {
                        when(vm.tab) {
                            0 -> Library(vm)
                            1 -> Journal(vm)
                            2 -> HubSettings(vm)
                            else -> Settings(vm)
                        }
                    }
                } else key(current.id) { Editor(vm,current,exit) }
            }
            if(vm.busy || vm.hubBusy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }
    if(leave) Ask("Вийти без збереження?","Незбережені зміни картки буде втрачено. Оригінали файлів залишаться на пристрої.","Вийти",{leave=false},true) {
        leave=false;vm.close()
    }
    if(vm.problem.isNotEmpty()) AlertDialog(onDismissRequest={vm.problem=""},containerColor=CardBg,
        title={Text("Дія не завершена")},text={Text(vm.problem)},confirmButton={TextButton({vm.problem=""}){Text("Зрозуміло")}})
}

@Composable fun Library(vm:StudioModel) {
    var search by rememberSaveable { mutableStateOf(vm.query.isNotEmpty()) }
    var stageMenu by remember { mutableStateOf(false) }
    val all=vm.studio.episodes
    val filtered=remember(all,vm.query,vm.filter,vm.stage) { all.filter { it.matches(vm.filter,vm.stage,vm.query) } }
    val state=rememberLazyListState()
    BackHandler(search && !vm.busy) { vm.query="";search=false }
    var previous by rememberSaveable { mutableStateOf("") }
    val fingerprint="${vm.filter}/${vm.stage}/${vm.query}/${all.firstOrNull()?.id}"
    LaunchedEffect(fingerprint) {
        if(previous!=fingerprint && all.isNotEmpty()) state.scrollToItem(0)
        previous=fingerprint
    }
    Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
        if(all.isEmpty()) {
            Welcome(vm)
            return@Column
        }
        LazyColumn(Modifier.weight(1f),state=state,contentPadding=PaddingValues(top=6.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Title("Мої серії",Modifier.weight(1f))
                    IconButton({search=!search;vm.query=""}) { Icon(if(search) Icons.Default.Close else Icons.Default.Search,"Пошук",tint=Dim) }
                    Box {
                        IconButton({stageMenu=true}) { Icon(Icons.AutoMirrored.Filled.List,"Фільтр за етапом",tint=if(vm.stage!=null) Gold else Dim) }
                        DropdownMenu(expanded=stageMenu,onDismissRequest={stageMenu=false}) {
                            DropdownMenuItem(text={Text("Усі етапи")},onClick={vm.stage=null;stageMenu=false})
                            Stage.entries.forEach { s ->
                                DropdownMenuItem(text={Text(s.label,color=s.color)},onClick={vm.stage=s;stageMenu=false})
                            }
                        }
                    }
                }
            }
            if(search) item { Field(vm.query,"Назва, теги або опис") { vm.query=it } }
            item { Choices(listOf("Усі","Pip & Cloud","FulFilms"),(vm.filter?.ordinal?:-1)+1) { vm.filter=Channel.entries.getOrNull(it-1) } }
            if(vm.stage!=null) item { TextButton({ vm.stage=null }) { Text(vm.stage?.label.orEmpty()); Icon(Icons.Default.Close,"Скинути етап") } }
            if(filtered.isEmpty()) {
                item { Panel {
                    Subhead("Нічого не знайдено")
                    TextButton({vm.clearFilters();search=false}) { Text("Скинути фільтри") }
                } }
            } else {
                item {
                    Row(Modifier.fillMaxWidth().padding(top=6.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                        Label("Усього · ${filtered.size}")
                        Label("Останні зміни вгорі")
                    }
                }
                items(filtered,key={it.id}) { e -> EpisodeRow(e,vm) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Action("Нова серія",Icons.Default.Add,!vm.busy) { search=false;vm.newCard() }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable private fun Welcome(vm:StudioModel) {
    val small=LocalConfiguration.current.screenHeightDp<710
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top=8.dp,bottom=20.dp),
        verticalArrangement=Arrangement.spacedBy(if(small) 12.dp else 19.dp)) {
        if(!small) Title("Мої серії")
        Column(Modifier.fillMaxWidth().clip(Rounded).background(CardBg)) {
            Viewfinder(Modifier.fillMaxWidth().height(if(small) 100.dp else 194.dp),guides=true)
            Column(Modifier.padding(if(small) 14.dp else 19.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Почніть із назви",fontSize=23.sp,lineHeight=28.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.5).sp)
                if(!small) {
                    Hint("Відео й обкладинку можна додати пізніше.")
                    Spacer(Modifier.height(3.dp))
                }
                Action("Створити серію",Icons.Default.Add,!vm.busy) { vm.newCard() }
            }
        }
        Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Subhead("Швидкий старт зі ШІ")
            if(!small) Hint("Виберіть, що підготувати для нової серії.")
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            for(template in listOf(Template.SCRIPT,Template.META)) {
                val first=template==Template.SCRIPT
                val accent=if(first) Mint else Sky
                Column(Modifier.weight(1f).fillMaxHeight().heightIn(min=50.dp).clip(Rounded).background(CardBg).clickable(!vm.busy) {vm.newCard(template)}
                    .padding(if(small) 12.dp else 15.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    if(!small) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                        RoundIcon(if(first) Icons.Default.Edit else Icons.AutoMirrored.Filled.List,accent)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint=Dim)
                    }
                    Text(template.label,fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=if(small) accent else MainText)
                }
            }
        }
    }
}

@Composable fun coverWidth()=if(androidx.compose.ui.platform.LocalDensity.current.fontScale>1.5f) 150.dp else 92.dp
@Composable fun Thumb(vm:StudioModel,clip:Clip,modifier:Modifier,channel:Channel=Channel.FUL) {
    var image by remember(clip) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(clip) {
        if(clip.present) image=withContext(Dispatchers.IO) { vm.files.preview(clip.uri,600) }
    }
    Box(modifier.clip(Narrow).background(Raised),contentAlignment=Alignment.Center) {
        val bitmap=image
        if(bitmap!=null) Image(bitmap.asImageBitmap(),"Обкладинка",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else if(clip.present) Icon(Icons.Default.Info,"Без попереднього перегляду",tint=Dim)
        else Column(Modifier.padding(4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Icon(Icons.Default.AddCircle,null,tint=channel.color)
            Text("Немає обкладинки",fontSize=11.sp,lineHeight=14.sp,color=Dim,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable fun EpisodeRow(e:Episode,vm:StudioModel) {
    val latest=vm.studio.tickets.firstOrNull { it.episodeId==e.id && it.pending }
        ?: vm.studio.response(e.id) ?: vm.studio.tickets.firstOrNull { it.episodeId==e.id }
    val review=e.stage in listOf(Stage.APPROVED,Stage.READY,Stage.PUBLISHED) || e.count==6 || e.stage==Stage.FIX
    val task=latest!=null && (!review || latest.pending || latest.result.isNotBlank())
    val script=latest==null && e.stage==Stage.IDEA && e.count==1
    val next=when {
        task && !latest?.result.isNullOrBlank() -> "Відкрити відповідь"
        latest?.pending==true -> "Перевірити передачу"
        task -> "Завдання · ${latest?.status}"
        script -> "Підготувати сценарій"
        else -> e.nextStep
    }
    Column(Modifier.fillMaxWidth().clip(Rounded).background(CardBg)) {
        Row(Modifier.fillMaxWidth().clickable(enabled=!vm.busy,onClickLabel="Відкрити серію") { vm.open(e) }
            .padding(15.dp),horizontalArrangement=Arrangement.spacedBy(14.dp),verticalAlignment=Alignment.CenterVertically) {
            Thumb(vm,e.cover,Modifier.width(coverWidth()).heightIn(min=96.dp).then(if(e.cover.present) Modifier.height(96.dp) else Modifier),e.channel)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Label(e.channel.label,e.channel.color)
                Text(e.title,fontWeight=FontWeight.Bold,fontSize=18.sp,lineHeight=22.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Badge(e.stage.label,e.stage.color)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            Label("Матеріали  ${e.count}/6")
            Spacer(Modifier.width(5.dp))
            repeat(6) { i -> Box(Modifier.weight(1f).height(5.dp).background(if(i<e.count) e.channel.color else Edge,CircleShape)) }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color=Edge)
        Row(Modifier.fillMaxWidth().clickable(enabled=!vm.busy) {
            when {
                task -> vm.inbox(e)
                script -> vm.open(e,2)
                e.count<6 -> { vm.open(e);e.firstMissing()?.let { vm.goTo(it) } }
                else -> vm.open(e,1)
            }
        }.heightIn(min=52.dp).padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(next,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=15.sp,color=Gold)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint=Gold)
        }
    }
}
@Composable fun Journal(vm:StudioModel) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=19.dp),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item { Title("Журнал дій") }
        if(vm.studio.events.isEmpty()) item {
            Panel {
                RoundIcon(Icons.AutoMirrored.Filled.List)
                Subhead("Тут буде історія серій")
                Hint("Зміни карток, ваші рішення й передані завдання з’являться тут.")
                Secondary("До студії") {vm.tab=0}
            }
        }
        items(vm.studio.events) { e ->
            Row(Modifier.fillMaxWidth().clip(Narrow).clickable { vm.studio.episodes.find { it.id==e.episodeId }?.let { vm.open(it) } }
                .padding(vertical=9.dp),horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                RoundIcon(Icons.Default.Check, Mint)
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Label(dateText(e.time))
                    Text(e.title,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                    Hint(e.text)
                }
            }
            HorizontalDivider(color=Edge)
        }
    }
}
