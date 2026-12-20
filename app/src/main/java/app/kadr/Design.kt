package app.kadr

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

val Night=Color(0xFF14161C)  // як Ink у «Штабі»
val Bar=Color(0xFF1E2129)
val CardBg=Color(0xFF1B202A)
val Raised=Color(0xFF282F3C)
val Edge=Color(0xFF333B49)
val MainText=Color(0xFFFFFBF4)
val Dim=Color(0xFFB2BBCB)
val Gold=Color(0xFFE8C46A)  // як Gold у «Штабі»
val Mint=Color(0xFF78DFC0)
val Sky=Color(0xFF91C4FF)
val Rose=Color(0xFFFF9C95)
val palette=darkColorScheme(
    background=Night, onBackground=MainText, surface=CardBg, surfaceContainer=CardBg,
    onSurface=MainText, surfaceVariant=Raised, onSurfaceVariant=Dim, outline=Color(0xFF667184),
    primary=Gold, onPrimary=Night, secondary=Mint, onSecondary=Night,
    secondaryContainer=Raised,onSecondaryContainer=MainText, error=Rose
)
val Rounded=RoundedCornerShape(22.dp)
val Narrow=RoundedCornerShape(15.dp)
val Stage.color get() = when(this) {
    Stage.APPROVED, Stage.PUBLISHED -> Mint
    Stage.FIX -> Rose
    Stage.READY -> Gold
    Stage.IDEA -> Dim
    else -> Sky
}
val Channel.color get()=if(this==Channel.PIP) Mint else Gold
fun dateText(time:Long):String = DateTimeFormatter.ofPattern("d MMM · HH:mm",Locale.forLanguageTag("uk-UA"))
    .format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

@Composable fun Title(text:String,modifier:Modifier=Modifier) {
    Text(text,modifier,fontSize=28.sp,lineHeight=34.sp,fontWeight=FontWeight.Bold,letterSpacing=(-0.8).sp)
}
@Composable fun Subhead(text:String, modifier:Modifier=Modifier) {
    Text(text,modifier,fontSize=18.sp,lineHeight=24.sp,letterSpacing=(-.25).sp,fontWeight=FontWeight.SemiBold)
}
@Composable fun Label(text:String,color:Color=Dim) {
    Text(text,fontWeight=FontWeight.Medium,color=color,fontSize=14.sp,lineHeight=19.sp)
}
@Composable fun Hint(text:String,color:Color=Dim) {
    Text(text,color=color,fontSize=14.sp,lineHeight=20.sp)
}
@Composable fun Badge(text:String,color:Color) {
    Row(Modifier.clip(CircleShape).background(color.copy(alpha=.11f)).padding(horizontal=11.dp,vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(6.dp).background(color,CircleShape))
        Text(text,color=color,fontSize=13.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}
@Composable fun RoundIcon(icon:ImageVector, color:Color=Gold) {
    Box(Modifier.size(40.dp).background(color.copy(alpha=.12f),RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center) {
        Icon(icon,null,tint=color,modifier=Modifier.size(22.dp))
    }
}
@Composable fun Panel(modifier:Modifier=Modifier,body:@Composable ColumnScope.()->Unit) {
    Column(modifier.fillMaxWidth().clip(Rounded).background(CardBg).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp),content=body)
}
@Composable fun Action(label:String, icon: ImageVector?=null, enabled:Boolean=true, onClick:()->Unit) {
    Button(onClick,Modifier.fillMaxWidth().heightIn(min=54.dp),enabled=enabled,shape=Narrow,
        contentPadding=PaddingValues(horizontal=12.dp,vertical=12.dp),
        colors=ButtonDefaults.buttonColors(containerColor=Gold,contentColor=Night,
            disabledContainerColor=Raised,disabledContentColor=Dim)) {
        if(icon!=null) { Icon(icon,null,Modifier.size(22.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label,fontSize=16.sp,fontWeight=FontWeight.Bold,textAlign=TextAlign.Center)
    }
}
@Composable fun Secondary(label:String,enabled:Boolean=true,icon:ImageVector?=null, onClick:()->Unit) {
    OutlinedButton(onClick,Modifier.fillMaxWidth().heightIn(min=48.dp),enabled=enabled,shape=Narrow,
        contentPadding=PaddingValues(horizontal=12.dp,vertical=10.dp),border=BorderStroke(1.dp,Edge)) {
        if(icon!=null) { Icon(icon,null,Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label,fontSize=15.sp,textAlign=TextAlign.Center)
    }
}
@Composable fun Field(value:String, label:String, limit:Int=200, lines:Int=1, enabled:Boolean=true,
                     placeholder:String?=null,onChange:(String)->Unit) {
    val focus=LocalFocusManager.current
    OutlinedTextField(value,{ onChange(it.take(limit)) },Modifier.fillMaxWidth(),enabled=enabled,
        label={Text(label)},singleLine=lines==1,minLines=lines,maxLines=if(lines==1) 1 else 12,shape=Narrow,
        placeholder=if(placeholder==null) null else { { Text(placeholder,color=Dim) } },
        keyboardOptions=KeyboardOptions(imeAction=if(lines==1) ImeAction.Done else ImeAction.Default),
        keyboardActions=KeyboardActions(onDone={ focus.clearFocus() }),
        colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=Color(0xFF465164),unfocusedContainerColor=Bar,focusedContainerColor=Bar))
    if(value.length>=limit*9/10) Hint("${value.length} / $limit",if(value.length==limit) Gold else Dim)
}
@Composable fun Choices(labels:List<String>,selected:Int, enabled:Boolean=true, onSelect:(Int)->Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().clip(Narrow).background(CardBg).padding(3.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        labels.forEachIndexed { index,text ->
            val active=selected==index
            Box(Modifier.weight(if(labels.size==3 && androidx.compose.ui.platform.LocalDensity.current.fontScale>1.5f) listOf(.99f,1.22f,.79f)[index] else 1f).clip(RoundedCornerShape(12.dp)).background(if(active) Raised else Color.Transparent)
                .selectable(active,enabled,Role.Tab) { onSelect(index) }.heightIn(min=48.dp).padding(horizontal=2.dp,vertical=6.dp),contentAlignment=Alignment.Center) {
                Text(text,fontSize=14.sp,lineHeight=17.sp,fontWeight=if(active) FontWeight.Bold else FontWeight.Medium,
                    color=if(active) Gold else Dim, textAlign=TextAlign.Center)
            }
        }
    }
}
@Composable fun Ask(title:String, body:String, action:String, dismiss:()->Unit, danger:Boolean=false, confirm:()->Unit) {
    AlertDialog(onDismissRequest=dismiss,title={Text(title)}, text={Text(body,Modifier.verticalScroll(rememberScrollState()))},containerColor=CardBg,
        dismissButton={TextButton(dismiss){ Text("Скасувати") }},
        confirmButton={TextButton(confirm){ Text(action,color=if(danger) Rose else Gold) }})
}

@Composable fun StatusLine(message:String, modifier:Modifier) {
    Box(modifier.semantics { liveRegion=LiveRegionMode.Polite },contentAlignment=Alignment.CenterStart) {
        Text(message,color=Mint,fontSize=14.sp,lineHeight=18.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}
