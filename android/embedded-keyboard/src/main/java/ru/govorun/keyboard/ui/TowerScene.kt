// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import ru.govorun.keyboard.R
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import kotlin.math.*

internal val navy=Color(0xFF102345)
internal val snow=Color(0xFFFFFBEC)
internal val gold=Color(0xFFFFCD48)
private val colors=listOf(
    Color(0xFF156895),Color(0xFF157D79),Color(0xFF188976),Color(0xFF62D6AC),
    Color(0xFFFFBC44),Color(0xFFF5794C),Color(0xFFE75056),Color(0xFFBA4468),
    Color(0xFF794289),Color(0xFF5950A4),Color(0xFF4162B3),Color(0xFF3474AC)
)
private fun tint(row:Int)=colors[row%colors.size]
private fun ink(row:Int)=if(row%colors.size in 3..5)navy else snow
private fun mix(a:Float,b:Float,t:Float)=a+(b-a)*t

/** Thick edge, recessed caps and a thin strip of reflected sky. */
private fun DrawScope.brick(x:Float,y:Float,w:Float,h:Float,face:Color,dots:Boolean=true) {
    val r=h*.16f
    val lip=h*.134f
    val left=x-w*.5f
    val top=y-h*.5f
    val p=Offset(left,top)
    val d=Size(w,h)
    val corner=CornerRadius(r)
    drawRoundRect(lerp(face,navy,.50f),p,d,corner)
    drawRoundRect(face,p,Size(w,h-lip),corner)
    drawLine(Color.White.copy(.31f),Offset(left+r,top+1.5f),Offset(left+w-r,top+1.5f),
        h*.055f,StrokeCap.Round)
    if(dots) {
        for(i in 0..1) {
            val center=Offset(left+if(i==0)r*1.52f else w-r*1.52f,y-lip*.5f)
            drawCircle(snow.copy(.24f),h*.079f,center+Offset(0f,h*.025f))
            drawCircle(navy.copy(.27f),h*.079f,center)
            drawLine(navy.copy(.28f),center-Offset(h*.03f,0f),center+Offset(h*.03f,0f),h*.02f)
        }
    }
}

private fun DrawScope.label(text:TextLayoutResult,x:Float,y:Float,w:Float,h:Float,tint:Color=Color.Unspecified) {
    val k=minOf(w/text.size.width.coerceAtLeast(1),h/text.size.height.coerceAtLeast(1))
    if(k<=0) return
    translate(x,y) {
        scale(k,k,Offset.Zero) {
            drawText(text, color=tint, topLeft=Offset(-text.size.width*.5f,-text.size.height*.5f))
        }
    }
}

private fun DrawScope.foundation(y:Float,row:Float,night:Boolean) {
    val side=if(night)Color(0xFF293159) else Color(0xFF285166)
    val face=if(night)Color(0xFF394178) else Color(0xFF447688)
    drawRect(side,Offset(64f,y+row*.16f),Size(272f,row*1.55f))
    for(i in 0..3) {
        val x=65f+68f*i
        drawRoundRect(face,Offset(x,y+row*.2f),Size(66f,row*.57f),CornerRadius(3f))
        drawRect(navy.copy(.21f),Offset(x,y+row*.2f),Size(66f,row*.16f))
    }
    drawRoundRect(navy,Offset(50f,y),Size(300f,row*.26f),CornerRadius(4f))
    drawRoundRect(if(night)Color(0xFF9FBBDC) else Color(0xFFFFE6B0),
        Offset(50f,y),Size(300f,row*.17f),CornerRadius(3f))
}

private fun DrawScope.dust(x:Float,y:Float,half:Float,row:Float,progress:Float,bonus:Boolean) {
    val t=progress
    val r=row*.135f*(1f-t)
    if(r<=0f)return
    for(i in 0..9) {
        val a=if(i%2==0)-1f else 1f
        val at=Offset(x+a*(half+row*t*(.44f+(i%5)*.24f)),y-row*(i%4+1)*.178f*4*t*(1f-t))
        rotate(24f*i+t*65f,at) {
            val b=r*(.66f+i%3*.25f)
            drawRoundRect(if(bonus && i%3!=0) gold else snow,at-Offset(b,b),Size(2*b,2*b),CornerRadius(2f))
        }
    }
}

/** Width is measured in 400 equal game units. At most four complete floors
 * move together, so no frame depends on the height of the whole tower. */
private class World(val height:Float) {
    val row=minOf(height*.111f,53f)
    val bottom=height-row*1.19f
    val start=row*.90f
    val activeH=row*1.37f
    val activeW=minOf(312f,233f+row*1.34f)
    val width=minOf(265f,205f+row*1.13f)
    fun x(index:Int)=200f+when(index%7) {1->-5f;2->3f;3->-1f;4->6f;5->-3f;else->0f}
    fun top(count:Int)=bottom-minOf(count,4)*row
}

private fun DrawScope.course(
    world:World,state:TowerProgress,labels:List<TextLayoutResult>,night:Boolean,
    enter:Float,hit:Boolean,visibleRecord:Int,
) = with(world) {
    val impact=if(hit)TowerMotion.settle(enter) else 0f
    val slide=if(state.cleared>=4)row*impact else 0f
    val top=top(state.cleared)+slide
    val base=top+state.cleared*row
    if (base<height) foundation(base,row,night)
    for (j in labels.indices) {
        val floor=state.cleared-labels.size+j
        val y=top+(labels.size-j-.5f)*row
        if(y-row*.5f>height)continue
        val x=x(floor)
        brick(x,y,width,row,tint(floor))
        label(labels[j],x,y-row*.074f,width-row*.85f,row*.685f,ink(floor))
    }
    if (visibleRecord>0 && visibleRecord>=state.cleared) {
        val markerY=top-row*(visibleRecord-state.cleared)
        if(markerY>start+row*.63f) {
            val color=if(night)gold else navy
            drawLine(color,Offset(12f,markerY),Offset(48f,markerY),2.1f,StrokeCap.Round)
            drawLine(color,Offset(15f,markerY),Offset(15f,markerY-row*.62f),2.4f,StrokeCap.Round)
            polygon(Color(0xFFEE4743),16f,markerY-row*.63f,42f,markerY-row*.45f,16f,markerY-row*.24f)
        }
    }
}

private fun DrawScope.piece(
    world:World,state:TowerProgress,text:TextLayoutResult,landed:TextLayoutResult,used:Float,t:Float,
    hit:Boolean,failed:Boolean,night:Boolean,motion:Boolean,
) = with(world) {
    val index=state.cleared
    val q=if(hit) TowerMotion.release(0f,t) else 0f
    val contact=TowerMotion.settle(t)
    val s=sin(PI.toFloat()*contact)
    val w=mix(activeW,width,q)+5f*s
    val h=mix(activeH,row,q)-row*.093f*s
    val x=mix(200f,x(index),q)
    val top=top(state.cleared)
    val shift=if(index>=4 && hit)contact*row else 0f
    val y1=top-activeH*.5f
    val drift=if(motion)TowerMotion.drift(used) else 0f
    val y=mix(mix(start,y1,drift),top-row*.5f,q)+shift+(row-h).coerceAtLeast(0f)*.5f
    val face=lerp(if(night)Color(0xFF273867) else Color(0xFFFFF8E3),tint(index),q)
    val low=if(night)Color(0xFFC6D6FF) else navy
    val mark=if(used>.82f)Color(0xFFFF664C) else if(used<.5f)gold else Color(0xFF43D2B9)
    fun block() {
        brick(x,y,w,h,face,dots=q>.8649f)
        val plain=hit && q>.09f
        val contrast=if(face.luminance()>.205f)navy else snow
        label(if(plain)landed else text,x,y-h*.09f,w-h*.78f,mix(h*.84f,h*.685f,q),
            if(plain)contrast else Color.Unspecified)
        if(t==0f) {
            val left=x-w*.5f+h*.16f
            val bar=y+h*.411f
            drawLine(low.copy(.43f),Offset(left,bar),Offset(2*x-left,bar),h*.058f,StrokeCap.Round)
            drawLine(mark,Offset(left,bar),Offset(left+2f*(x-left)*(1f-used),bar),h*.065f,StrokeCap.Round)
            drawCircle(low,h*.061f,Offset(x,bar))
            drawCircle(if(used<=.5f)gold else snow,h*.033f,Offset(x,bar))
        }
    }
    if(failed) {
        for(i in 0..1) {
            val side=if(i==0)-1f else 1f
            val path=Path().apply {
                moveTo(x-w*.03f,y-h)
                lineTo(x+w*.026f,y-h*.16f)
                lineTo(x-w*.016f,y+h*.016f)
                lineTo(x+w*.045f,y+h)
                lineTo(x+w*side,y+h)
                lineTo(x+w*side,y-h)
                close()
            }
            translate(side*(w*.73f*t),row*(t*t*3.1f-t)) {
                rotate(side*33f*t,Offset(x,y)) { clipPath(path) { block() } }
            }
        }
    } else block()
    if(hit && t>TowerMotion.IMPACT) dust(x,top+shift,w*.46f,row,contact,index%5==4)
}

// Keep the falling word and the last four floors on the same scale. In a
// short play area constrain the width too so blocks do not stretch sideways.
private inline fun DrawScope.drawTower(crossinline draw: DrawScope.(World) -> Unit) {
    if (size.minDimension <= 0f) return
    val factor = minOf(size.width / 400f, size.height / 360f)
    val world = World(size.height / factor)
    translate(left = (size.width - 400f * factor) / 2f) {
        scale(factor, factor, Offset.Zero) { draw(world) }
    }
}

@Composable
internal fun TowerScene(
    progress:TowerProgress, next:TowerProgress?, deck:TowerDeck, typed:String,
    rejected:Boolean, remaining:()->Float, crossing:()->Float, personalBest:Int, modifier:Modifier,
) {
    val night=MaterialTheme.colorScheme.surface.luminance()<.32f
    val word=deck.target(progress.step)
    val motion=ValueAnimator.areAnimatorsEnabled()
    val type=MaterialTheme.typography.headlineLarge.copy(fontSize=44.sp,
        lineHeight=androidx.compose.ui.unit.TextUnit.Unspecified,
        fontWeight=FontWeight.Bold,letterSpacing=0.sp,color=if(night)snow else navy)
    val measure=rememberTextMeasurer(cacheSize=12)
    val labels=remember(progress.floors,deck,type) {
        progress.floors.map { measure.measure(deck.target(it),style=type,softWrap=false,maxLines=1) }
    }
    val plain=remember(word,type) { measure.measure(word,style=type,softWrap=false,maxLines=1) }
    val active=remember(typed,word,rejected,type) {
        measure.measure(buildAnnotatedString {
            val entered = typed.length
            word.forEachIndexed { i,ch ->
                val cursor=entered>0 && i==entered
                val color=when {
                    rejected && (cursor || entered==0) -> if(night) Color(0xFFFFA699) else Color(0xFFA72C15)
                    i<entered -> if(night) Color(0xFF62F1D1) else Color(0xFF00755E)
                    else -> type.color
                }
                withStyle(SpanStyle(color=color,textDecoration=if(cursor)TextDecoration.Underline else null)) {
                    append(typed.getOrNull(i) ?: ch)
                }
            }
        },style=type,softWrap=false,maxLines=1)
    }
    val hit=next!=null && next.cleared>progress.cleared
    Box(modifier.clipToBounds().semantics { contentDescription="$word. Этажей — ${progress.cleared}." }) {
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val slide=if(hit)crossing() else 0f
            drawTower { course(it,progress,labels,night,slide,hit,personalBest) }
        }
        Canvas(Modifier.matchParentSize()) {
            val t=crossing()
            drawTower { piece(it,progress,active,plain,remaining(),t,hit,next!=null && !hit,night,motion) }
        }
    }
}

@Composable
private fun rememberTowerLabels(words: List<String>): List<TextLayoutResult> {
    val style = MaterialTheme.typography.headlineLarge.copy(fontSize = 42.sp,
        lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified, fontWeight = FontWeight.Bold)
    val measure = rememberTextMeasurer()
    return remember(words, style, measure) {
        words.map { measure.measure(it, style = style, softWrap = false, maxLines = 1) }
    }
}

@Composable
internal fun TowerFinishScene(score: TowerProgress, deck: TowerDeck, modifier: Modifier) {
    val night = MaterialTheme.colorScheme.surface.luminance() < .32f
    val floors = remember(score.floors, deck) { score.floors.map { deck.target(it) } }
    val words = rememberTowerLabels(floors)
    val bird = painterResource(R.drawable.ic_govorun_bird)
    val motion = remember { Animatable(1f) }
    var wave by remember { mutableIntStateOf(0) }
    LaunchedEffect(wave) {
        if (wave != 0 && ValueAnimator.areAnimatorsEnabled()) {
            motion.snapTo(0f)
            motion.animateTo(1f, tween(580, easing = LinearEasing))
        }
    }
    val interactive = if (words.isEmpty()) modifier else modifier
        .semantics { contentDescription = "Башня, " + towerHeight(score.cleared) + ". " +
            score.floors.asReversed().joinToString(", ") { deck.target(it) } }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
            enabled = ValueAnimator.areAnimatorsEnabled(), onClickLabel = "Помахать флагом") { wave++ }
    Canvas(interactive.clipToBounds()) {
        if (size.minDimension <= 0f) return@Canvas
        val phase = motion.value
        val bounce = sin(phase * PI.toFloat() * 2f) * (1f - phase)
        val scale = minOf(size.width / 400f, size.height / 290f)
        val height = size.height / scale
        val row = minOf(53f, height / (maxOf(words.size, 3) + 2.65f))
        val base = height - .78f * row
        val top = base - words.size * row
        translate((size.width - 400f * scale) / 2f, 0f) {
            scale(scale, scale, Offset.Zero) {
                foundation(base, row, night)
                if (words.isEmpty()) return@scale
                words.forEachIndexed { index, text ->
                    val floor = score.cleared - words.size + index
                    val x = 200f + when (floor % 4) { 0 -> 0f; 1 -> -5f; 2 -> 4f; else -> -2f }
                    val rise = bounce * .12f * (index + 1) / words.size
                    val y = base - row * (index + .5f + rise)
                    brick(x, y, 246f, row, tint(floor))
                    label(text, x, y - .074f * row, 200f, .73f * row, ink(floor))
                }
                val hop = bounce * row * .12f
                rotate(bounce * 6f, Offset(183f, top - hop)) {
                    pennant(183f, top - hop, row / 48f, bird)
                }
                if (phase < 1f) dust(200f, top - hop, 116f, row, phase, bonus = true)
            }
        }
    }
}

private fun DrawScope.pennant(x: Float, top: Float, factor: Float, bird: Painter) {
    translate(x, top) {
        scale(factor, factor, Offset.Zero) {
            drawLine(navy, Offset.Zero, Offset(0f, -70f), 5f, StrokeCap.Round)
            drawCircle(gold, 5f, Offset(0f, -71f))
            polygon(Color(0xFFE34750), 2f,-65f, 76f,-65f, 61f,-44f, 76f,-23f, 2f,-23f)
            translate(11f, -64f) {
                with(bird) { draw(Size(40f, 40f), colorFilter = ColorFilter.tint(snow)) }
            }
        }
    }
}

/** The lobby and the history reuse the same bricks, plinth and flag as the game. */
@Composable
internal fun TowerModel(
    modifier: Modifier,
    floors: Int,
    tallest: Int,
    selected: Boolean,
    previewText: String? = null,
) {
    val night = MaterialTheme.colorScheme.surface.luminance() < .32f
    val bird = painterResource(R.drawable.ic_govorun_bird)
    val preview = previewText != null
    val labels = if (previewText == null) emptyList() else {
        // Bricks are placed from the foundation up. Read the sentence from the top.
        val words = remember(previewText) { previewText.split(' ').asReversed() }
        rememberTowerLabels(words)
    }
    val scene = if (previewText == null) modifier else modifier.semantics { contentDescription = previewText }
    Canvas(scene) {
        if (size.minDimension <= 0f) return@Canvas
        val w = minOf(size.width * .82f, size.height * .64f)
        val center = size.width / 2f
        val unit = w / 288f
        val foot = size.height - 46f * unit
        val room = foot - minOf(w * .44f, size.height * .28f)
        // Scale every tower against the same record so different scores never look tied.
        val limit = minOf(room, minOf(tallest, 18) * w * .30f)
        val height = if (preview) minOf(room, w * 1.05f) else limit * floors / tallest.coerceAtLeast(1)
        val total = if (preview) labels.size else minOf(floors, maxOf(1, (height / (w * .25f)).roundToInt()))
        val row = if (total == 0) 0f else height / total
        translate(center - 200f * unit, foot) {
            scale(unit, unit, Offset.Zero) { foundation(0f, 53f, night) }
        }
        for (i in 0 until total) {
            val loose = preview && i == total - 1
            val x = center + w * when {
                loose -> .045f
                i % 3 == 1 -> .023f
                i % 3 == 2 -> -.021f
                else -> 0f
            }
            val y = foot - row * (i + .5f) - if (loose) row * .72f else 0f
            val color = tint(i + 1)
            rotate(if (loose) -6f else 0f, Offset(x, y)) {
                brick(x, y, w, row, if (selected) color else lerp(color, navy, .37f))
                if (preview) label(labels[i], x, y - .074f * row, w - .86f * row, .73f * row, ink(i + 1))
            }
        }
        if (selected && !preview) {
            val flag = minOf(unit * 2.45f, size.height / 300f)
            pennant(center - flag * 24f, foot - height, flag, bird)
        }
    }
}
