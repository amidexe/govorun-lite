// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*

/** A static display list. Only the actors in front of this layer need frames. */
@Composable
internal fun TowerSky(stage: Int, modifier: Modifier) {
    val night = MaterialTheme.colorScheme.surface.luminance() < .32f
    Canvas(modifier.clipToBounds().graphicsLayer()) {
        val w = size.width
        val h = size.height
        if (w < 1f || h < 1f) return@Canvas
        val variant = stage % 3
        val dayTop = when (variant) {
            1 -> Color(0xFF81CEEF)
            2 -> Color(0xFFA8BAF2)
            else -> Color(0xFF61D8DB)
        }
        val sky = if (night) Brush.verticalGradient(
            0f to Color(0xFF0A1033), .32f to Color(0xFF15225A),
            .59f to Color(0xFF38519B), .78f to Color(0xFFB88EDF)
        ) else Brush.verticalGradient(
            0f to dayTop, .29f to Color(0xFF93E4E5),
            .59f to Color(0xFFFFEDC1), .78f to Color(0xFFFFBE81)
        )
        drawRect(sky)
        val sun = Offset(w*.791f,h*.513f)
        val radius = minOf(w*.091f,h*.084f)
        val glow = if (night) Color(0xFFAF9EFF) else Color(0xFFFFE576)
        drawCircle(Brush.radialGradient(listOf(glow.copy(.67f),glow.copy(0f)),sun,3.8f*radius),
            3.8f*radius,sun)
        if (night) {
            aurora(w,h,variant)
            for (i in 0..52) {
                val x = ((i*187+91)%389+4)*w/400f
                val y = ((i*i*73+173)%212+17)*h/420f
                val r = radius * if (i%7==0) .04f else .018f
                drawCircle(Color.White.copy(.42f+(i%3)*.14f),r,Offset(x,y))
                if (i%13==0) {
                    drawLine(Color.White.copy(.78f),Offset(x,y-r*3),Offset(x,y+r*3),r*.62f)
                    drawLine(Color.White.copy(.78f),Offset(x-r*2,y),Offset(x+r*2,y),r*.62f)
                }
            }
            // Two circular arcs, so the sky remains visible in the crescent.
            translate(sun.x,sun.y) {
                val moon = Path().apply {
                    moveTo(radius*.18f,-radius*.85f)
                    cubicTo(radius*1.41f,-radius*.42f,radius*.48f,radius*1.53f,-radius*.77f,radius*.48f)
                    cubicTo(radius*.08f,radius*.64f,radius*.57f,-radius*.17f,radius*.18f,-radius*.85f)
                    close()
                }
                drawPath(moon,Color(0xFFFFF3DC))
            }
        } else {
            drawCircle(Color(0xFFFFFCE1),radius,sun)
            fun cloud(cx:Float,cy:Float,r:Float) {
                val c=Color(0xFFFFF9E6)
                val p=Path().apply {
                    moveTo(cx-r,cy)
                    quadraticTo(cx-r*.95f,cy-r*.19f,cx-r*.53f,cy-r*.17f)
                    cubicTo(cx-r*.5f,cy-r*.48f,cx+r*.08f,cy-r*.63f,cx+r*.19f,cy-r*.23f)
                    quadraticTo(cx+r*.7f,cy-r*.28f,cx+r*.82f,cy-r*.095f)
                    quadraticTo(cx+r*1.09f,cy-r*.08f,cx+r*1.18f,cy)
                    close()
                }
                drawPath(p,c.copy(.81f))
                drawLine(c.copy(.64f),Offset(cx-.51f*r,cy+r*.075f),Offset(cx+.43f*r,cy+r*.075f),r*.045f,StrokeCap.Round)
            }
            cloud(w*.06f,h*.398f,radius*1.78f)
            cloud(w*.958f,h*.342f,radius*1.35f)
            cloud(w*.65f,h*.551f,radius*.93f)
            cloud(w*.971f,h*.486f,radius*.81f)
        }
        scale(w/400f,h/420f,Offset.Zero) { mountains(night,variant) }
    }
}

internal fun DrawScope.polygon(color: Color,vararg xy: Float) {
    val path = Path()
    path.moveTo(xy[0],xy[1])
    for(i in 2 until xy.size step 2) path.lineTo(xy[i],xy[i+1])
    path.close()
    drawPath(path,color)
}

private fun DrawScope.aurora(w: Float,h: Float,scene: Int) {
    fun ribbon(top: Float,slope: Float,accent: Color) {
        val y = h*top
        val dy = h*slope
        val p = Path().apply {
            moveTo(-.12f*w,y)
            cubicTo(w*.18f,y+dy,w*.19f,y+dy*.36f,w*.54f,y+dy*1.07f)
            cubicTo(w*.72f,y+dy*1.49f,w*.81f,y+dy*.44f,w*1.15f,y+dy*.84f)
            lineTo(w*1.15f,y+dy*.84f-h*.18f)
            cubicTo(w*.81f,y+dy*.44f-h*.18f,w*.72f,y+dy*1.49f,w*.54f,y+dy*1.07f-h*.10f)
            cubicTo(w*.19f,y+dy*.36f-h*.13f,w*.18f,y+dy-h*.19f,-w*.12f,y-h*.09f)
            close()
        }
        drawPath(p,Brush.linearGradient(
            0f to accent.copy(0f),.36f to accent.copy(.07f),.82f to accent.copy(.57f),1f to accent.copy(.11f),
            start=Offset(0f,y-h*.16f),end=Offset(-w*.1f,y+h*.016f)))
    }
    ribbon(.46f,.16f,Color(0xFF36E4DC))
    ribbon(.56f,.038f,Color(0xFFA785FF))
    scale(-1f,1f,Offset(w*.5f,h*.5f)) { ribbon(.36f+scene*.02f,.21f,Color(0xFF38D9C6)) }
}

private fun DrawScope.mountains(night:Boolean,stage:Int) {
    val distant = if (night) Color(0xFF545DA1) else Color(0xFF93BDBE)
    val stone = if (night) Color(0xFF334987) else Color(0xFF6CA4AD)
    val light = if (night) Color(0xFF7583C8) else Color(0xFFC5D6C8)
    val snow = if (night) Color(0xFFD8BFE9) else Color(0xFFFFF5D6)
    val back = if (night) Color(0xFF23356B) else Color(0xFF3C8794)
    val middle = if (night) Color(0xFF1C2956) else Color(0xFF186979)
    val front = if (night) Color(0xFF101D41) else Color(0xFF0F4756)
    polygon(distant,0f,256f,94f,213f,161f,251f,197f,235f,240f,268f,273f,244f,318f,273f,
        400f,212f,400f,360f,0f,360f)
    fun peak(x: Float,y: Float,width: Float) {
        val half=width*.51f
        val t=(339f-y)
        polygon(stone,x-half,330f,x-.39f*half,y+.29f*t,x-.24f*half,y+.23f*t,x,y,
            x+.24f*half,y+.28f*t,x+.36f*half,y+.30f*t,x+half,335f)
        polygon(light,x,y,x+.24f*half,y+.28f*t,x+.36f*half,y+.30f*t,x+half,335f,
            x+.13f*half,y+.51f*t,x+.18f*half,y+.43f*t)
        polygon(snow,x-.43f*half,y+.34f*t,x-.39f*half,y+.29f*t,x-.24f*half,y+.23f*t,x,y,
            x+.24f*half,y+.28f*t,x+.36f*half,y+.30f*t,x+.51f*half,y+.47f*t,x+.21f*half,y+.31f*t,
            x+.24f*half,y+.38f*t,x+.025f*half,y+.105f*t,x-.09f*half,y+.30f*t,x-.13f*half,y+.21f*t)
    }
    peak(120f,238f-stage*5f,202f)
    peak(360f,214f+stage*9f,232f)
    peak(54f,192f+stage*7f,279f)
    polygon(back,0f,256f,52f,247f,76f,255f,112f,264f,156f,291f,242f,311f,
        306f,278f,358f,266f,400f,234f,400f,355f,0f,355f)
    for (side in 0..1) {
        scale(if(side==0)1f else -1f,1f,Offset(200f,210f)) {
            val horizon=if(side==0) 268f else 279f
            polygon(middle,0f,horizon,66f,horizon+22f,114f,horizon+30f,193f,335f,0f,350f)
            for(i in 0..25) {
                val x=i*6.4f
                val h=(26-i)*(.35f+((i*3+side)%5)*.079f)
                val y=horizon+(335f-horizon)*i/28f+4f
                polygon(middle,x-h*.41f,y,x,y-h,x+h*.41f,y)
            }
            polygon(front,0f,horizon+24f,42f,horizon+31f,93f,338f,0f,346f)
            for(i in 0..11) {
                val x=i*6.9f
                val r=(12-i)*(1.8f+((i*3+side)%4)*.72f)
                val y=horizon+28f+(315f-horizon)*i/12f
                polygon(front,x-r*.28f,y,x-r*.12f,y-r*.42f,x-r*.23f,y-r*.42f,
                    x-r*.07f,y-r*.71f,x-r*.15f,y-r*.71f,x,y-r*1.21f,x+r*.23f,y-r*.42f,
                    x+r*.12f,y-r*.42f,x+r*.31f,y)
            }
        }
    }
    // Successive ridges meet the bottom edge at every aspect ratio.
    polygon(middle,0f,311f,68f,337f,133f,348f,271f,335f,371f,288f,400f,276f,
        400f,421f,0f,421f)
    polygon(front,0f,280f,50f,318f,128f,351f,244f,371f,339f,346f,400f,295f,
        400f,421f,0f,421f)
    val needles=if(night)Color(0xFF0A142E) else Color(0xFF0B3C45)
    for (side in 0..1) {
        scale(if(side==0)1f else -1f,1f,Offset(200f,210f)) {
            for(i in 0..9) {
                val x=i*12f+4f
                val y=302f+i*8f-(i*11%21)
                val r=if(i==2 || i==5)35f else 21f
                polygon(needles,x-r*.67f,y+r*2.7f,x-r*.31f,y+r*1.72f,x-r*.51f,y+r*1.72f,
                    x-r*.17f,y+r,x-r*.36f,y+r,x,y,x+r*.36f,y+r,x+r*.17f,y+r,
                    x+r*.51f,y+r*1.72f,x+r*.31f,y+r*1.72f,x+r*.67f,y+r*2.7f)
            }
        }
    }
    polygon(needles,0f,327f,124f,391f,249f,407f,400f,323f,400f,421f,0f,421f)
}
