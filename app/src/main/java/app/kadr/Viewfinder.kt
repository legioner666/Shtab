package app.kadr

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.*
import kotlin.random.Random

// Responsive cover placeholder. Geometry and seeded texture are cached at the final view size.
@Composable fun Viewfinder(modifier:Modifier, cool:Boolean=false, guides:Boolean=false) {
    Box(modifier.clipToBounds().drawWithCache {
        val w=size.width
        val h=size.height
        val rng=Random(if(cool) 12 else 27)
        val horizon=.70f*h
        val sun=Offset(w*(if(guides) .615f else .56f), .405f*h)
        val r=min(w*.21f,h*.18f)
        fun tone(warm:Long,cold:Long)=Color(if(cool) cold else warm)
        val sky=Brush.verticalGradient(0f to tone(0xFF46436D,0xFF1B3059),
            .33f to tone(0xFFF0806A,0xFF4379AE), .66f to tone(0xFFFFD683,0xFF80E4CF),
            1f to Color(0xFFFFE6A3),endY=horizon)
        val lit=tone(0xFFFFE6A8,0xFFDCFFFC)
        val radiance=Brush.radialGradient(listOf(lit.copy(alpha=.49f),Color.Transparent),sun,r*2.7f)
        val lake=Brush.verticalGradient(listOf(tone(0xFFFFBB71,0xFF9ADCD0),tone(0xFFB96262,0xFF325981),Color(0xFF222641)),horizon,h)
        fun ridge(heights:List<Float>,variance:Float):Path {
            val p=Path()
            p.moveTo(0f,horizon)
            fun split(x:Float,y:Float,xx:Float,yy:Float,k:Int,v:Float) {
                if(k==0) { p.lineTo(xx,yy);return }
                val mx=(x+xx)/2
                val my=(y+yy)/2+(rng.nextFloat()-.5f)*v
                split(x,y,mx,my,k-1,v*.58f);split(mx,my,xx,yy,k-1,v*.58f)
            }
            p.lineTo(0f,h*heights.first())
            val step=w/heights.lastIndex
            for(i in 0 until heights.lastIndex) split(step*i,h*heights[i],step*(i+1),h*heights[i+1],4,h*variance)
            p.lineTo(w,horizon);p.close()
            return p
        }
        val distant=ridge(listOf(.42f,.34f,.45f,.40f,.51f,.43f,.55f,.49f,.52f,.42f,.50f,.46f,.37f),.048f)
        val middle=ridge(listOf(.36f,.42f,.50f,.46f,.56f,.59f,.61f,.55f,.56f,.47f,.44f),.035f)
        val near=ridge(listOf(.46f,.53f,.55f,.62f,.66f,.69f,.67f,.63f,.59f,.52f,.41f),.023f)
        val left=Path().apply { moveTo(0f,.59f*h);lineTo(w*.32f,h*.76f); lineTo(.15f*w,h*.8f);lineTo(w*.46f,h);lineTo(0f,h);close() }
        val right=Path().apply { moveTo(w,.53f*h);lineTo(w*.74f,h*.78f);lineTo(w*.91f,h*.83f);lineTo(w*.64f,h);lineTo(w,h);close() }
        fun pine(x:Float,y:Float,s:Float,path:Path) {
            path.moveTo(x,y-s)
            for(i in 1..7) {
                val d=s*(.038f+i*.017f)
                val b=y-s+s*.13f*i
                path.lineTo(x+d,b);path.lineTo(x+d*.36f,b-s*.038f)
            }
            path.lineTo(x+s*.018f,y);path.lineTo(x-s*.018f,y)
            for(i in 7 downTo 1) {
                val d=s*(.038f+i*.017f)
                val b=y-s+s*.13f*i
                path.lineTo(x-d*.36f,b-s*.038f);path.lineTo(x-d,b)
            }
            path.close()
        }
        val trees=Path()
        val forest=Path()
        for(side in 0..1) {
            fun xx(t:Float)=if(side==0) t*w else (1-t)*w
            repeat(if(guides) 130 else 38) {
                val t=rng.nextFloat()*(if(side==0) .32f else .26f)
                pine(xx(t),h*((if(side==0) .59f else .53f)+t*(if(side==0) .515f else .957f)),h*(.012f+rng.nextFloat()*.166f)*(1-2.9f*t),forest)
            }
            trees.moveTo(xx(0f),h*.87f); trees.lineTo(xx(.34f),h*1.04f)
            trees.lineTo(xx(0f),h*1.04f); trees.close()
            repeat(if(guides) 52 else 14) {
                val t=rng.nextFloat()*.34f
                pine(xx(t),h*(.89f+t*.48f),h*(.13f+rng.nextFloat()*.46f)*(1-2.3f*t),trees)
            }
            if(guides) {
                pine(xx(.041f),.99f*h,(if(side==0) .83f else .68f)*h,trees)
                pine(xx(.103f),.98f*h,(if(side==0) .56f else .74f)*h,trees)
            }
        }
        val glints=Path().apply {
            repeat(if(guides) 90 else 32) {
                val a=rng.nextFloat()
                val x=sun.x+(rng.nextFloat()-.5f)*r*(.58f+a*1.6f)
                val y=horizon+h*a*.30f
                val d=r*(rng.nextFloat()*.36f+.045f)
                moveTo(x-d,y);lineTo(x+d,y);lineTo(x+d*.4f,y+h*.008f);close()
            }
        }
        val clouds=Path().apply {
            repeat(18) {
                val x=rng.nextFloat()*w
                val y=h*(.13f+.27f*rng.nextFloat())
                val length=w*rng.nextFloat()*.145f
                moveTo(x-length,y);quadraticTo(x,y-h*.018f,x+length,y-h*.011f)
                lineTo(x+.34f*length,y+h*.003f);close()
            }
        }
        val stars=List(if(guides) 58 else 15){ Offset(rng.nextFloat()*w,rng.nextFloat()*h*.31f) }
        val foreground=Color(0xFF101825)
        val fade=Brush.verticalGradient(listOf(Color.Transparent,Bar.copy(alpha=.3f)),.8f*h,h)
        onDrawBehind {
            drawRect(sky);drawCircle(radiance,r*2.7f,sun);drawCircle(lit,r,sun)
            drawPath(clouds,lit.copy(alpha=.30f))
            stars.forEachIndexed { i,o -> drawCircle(Color.White.copy(alpha=.63f),h*(if(i%6==0) .0034f else .0016f),o) }
            drawPath(distant,tone(0xFFCB6A61,0xFF52859A))
            drawPath(middle,tone(0xFF804762,0xFF355074))
            drawPath(near,tone(0xFF483652,0xFF263B59))
            drawRect(lake,Offset(0f,horizon),Size(w,h-horizon))
            drawPath(glints,lit.copy(alpha=.67f))
            drawPath(forest,Color(0xFF222338)); drawPath(left,Color(0xFF222338));drawPath(right,Color(0xFF222338))
            drawPath(trees,foreground);drawRect(fade)
            if(guides) {
                for(i in 0..3) {
                    val sx=if(i%2==0) 1 else -1
                    val sy=if(i<2) 1 else -1
                    val c=Offset(w*(.5f-sx*.448f),h*(.5f-sy*.407f))
                    val col=Color.White.copy(alpha=.86f)
                    drawLine(col,c,c+Offset(h*sx*.081f,0f),h*.010f,StrokeCap.Round)
                    drawLine(col,c,c+Offset(0f,h*sy*.081f),h*.010f,StrokeCap.Round)
                }
                for(i in 0..2) {
                    val at=Offset(w*(.342f+.054f*i),h*listOf(.28f,.22f,.30f)[i])
                    val s=h*listOf(.033f,.021f,.017f)[i]
                    drawPath(Path().apply {
                        moveTo(at.x-s,at.y-s*.4f); quadraticTo(at.x-s*.4f,at.y-s*.33f,at.x,at.y+s*.08f)
                        quadraticTo(at.x+s*.19f,at.y-s*.43f,at.x+s,at.y-s*.56f)
                    },foreground,style=Stroke(h*.007f,cap=StrokeCap.Round))
                }
            }
        }
    })
}
