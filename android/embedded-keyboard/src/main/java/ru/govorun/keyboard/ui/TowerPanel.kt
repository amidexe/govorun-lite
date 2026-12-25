// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.adamglin.phosphoricons.Fill
import com.adamglin.phosphoricons.fill.Heart
import com.adamglin.phosphoricons.regular.Heart
import com.adamglin.phosphoricons.regular.Trophy
import com.adamglin.phosphoricons.regular.Stack
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.ArrowLeft
import com.adamglin.phosphoricons.regular.PauseCircle
import com.adamglin.phosphoricons.regular.SpeakerHigh
import com.adamglin.phosphoricons.regular.SpeakerSlash

@Composable
fun TowerAction(label: String, onClick: () -> Unit, loading: Boolean = false,
                icon: @Composable (() -> Unit)? = null) {
    Button(onClick = onClick, enabled = !loading, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = gold, contentColor = navy)) {
        if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else {
            icon?.let { it(); Spacer(Modifier.width(10.dp)) }
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun TowerHeader(
    progress:TowerProgress, sound:Boolean, toggle:()->Unit, pause:()->Unit,
) {
    val night = MaterialTheme.colorScheme.surface.luminance() < .32f
    val ink = if(night) Color.White else Color(0xFF112842)
    CompositionLocalProvider(LocalContentColor provides ink) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(50.dp)) {
            val scale = LocalDensity.current.fontScale
            val small = maxWidth < 348.dp || scale>1.2f
            val showBest = !small && maxWidth >= 402.dp && scale<=1.05f
            Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
                if (!small) IconButton(onClick=pause) { Icon(PhosphorIcons.Regular.ArrowLeft,"Назад") }
                else Spacer(Modifier.width(10.dp))
                Icon(PhosphorIcons.Regular.Stack,"Этажей",Modifier.size(24.dp))
                Text(progress.cleared.toString(),Modifier.padding(start=5.dp),style=MaterialTheme.typography.titleLarge,
                    maxLines=1,fontWeight=FontWeight.Bold)
                if (!small) {
                    Text("Ур. ${progress.level}",Modifier.padding(start=10.dp),
                        style=MaterialTheme.typography.labelLarge, maxLines=1,
                        fontWeight=FontWeight.Bold)
                }
                val available=TowerProgress.LIMIT-progress.misses
                Column(Modifier.weight(1f).semantics {
                    contentDescription = "Осталось жизней — $available" +
                        if (progress.misses > 0) ". Слов подряд без исправлений — ${progress.chain}" else ""
                }, horizontalAlignment = Alignment.CenterHorizontally) {
                    val heart = if(night) Color(0xFFFF839A) else Color(0xFFBF1744)
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(TowerProgress.LIMIT) { i ->
                            Icon(if(i<available)PhosphorIcons.Fill.Heart else PhosphorIcons.Regular.Heart,null,
                                Modifier.size(if(small)16.dp else 20.dp),
                                tint=if(i>=available)ink.copy(.48f) else heart)
                        }
                    }
                    if (progress.misses > 0) {
                        Row(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            repeat(TowerProgress.CLEAN_WORDS) { i ->
                                Box(Modifier.size(if (small) 16.dp else 20.dp, 4.dp)
                                    .background(if (i < progress.chain) heart else ink.copy(.22f), MaterialTheme.shapes.small))
                            }
                        }
                    }
                }
                if(showBest) {
                    Icon(PhosphorIcons.Regular.Trophy,"Рекорд",Modifier.size(21.dp))
                    Text(progress.best.toString(),Modifier.padding(start=4.dp,end=8.dp),
                        style=MaterialTheme.typography.titleMedium,maxLines=1,fontWeight=FontWeight.Bold)
                }
                IconButton(onClick=toggle) {
                    Icon(if(sound) PhosphorIcons.Regular.SpeakerHigh else PhosphorIcons.Regular.SpeakerSlash,
                        if(sound) "Выключить звук" else "Включить звук")
                }
                IconButton(onClick=pause) { Icon(PhosphorIcons.Regular.PauseCircle,"Пауза") }
            }
        }
    }
}

@Composable
internal fun TowerWord(line:List<String>,index:Int,rejected:Boolean,feedback:String,
                       suggestSwipe: Boolean = false, onSkip: (() -> Unit)? = null) {
    val colors=MaterialTheme.colorScheme
    val night=colors.surface.luminance()<.32f
    val accent=if(night)Color(0xFF79F2D8) else Color(0xFF006A64)
    val sentence=buildAnnotatedString {
        for ((i,part) in line.withIndex()) {
            if(i>0) append(' ')
            withStyle(SpanStyle(color=if(i==index)accent else colors.onSurface,
                fontWeight=if(i==index)FontWeight.Bold else FontWeight.Medium,
                textDecoration=if(i==index)TextDecoration.Underline else null)) {
                append(if(i==0) part.replaceFirstChar { it.uppercase() } else part)
            }
        }
    }
    Box(Modifier.fillMaxSize()
        .background(if(night)Color(0xFF10132A) else Color(0xFFFFFBF0)).padding(horizontal=10.dp),
        contentAlignment=Alignment.Center) {
        if (onSkip != null) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Можно повторить", modifier = Modifier.weight(1f), color = colors.onSurface,
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 16.sp))
                FilledTonalButton(onClick = onSkip, contentPadding = PaddingValues(horizontal = 18.dp)) {
                    Text("Дальше")
                }
            }
        } else if(feedback.isNotEmpty()) {
            Text(feedback,style=MaterialTheme.typography.bodyMedium,color=if(rejected) colors.error else accent,
                maxLines=2,textAlign=TextAlign.Center,autoSize=TextAutoSize.StepBased(10.sp,16.sp),
                modifier=Modifier.semantics { liveRegion=LiveRegionMode.Polite })
        } else if (suggestSwipe) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(sentence, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    autoSize = TextAutoSize.StepBased(10.sp, 17.sp))
                Text("Для свайпа ведите пальцем от буквы к букве", color = accent,
                    style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    autoSize = TextAutoSize.StepBased(10.sp, 14.sp))
            }
        } else {
            Text(sentence,style=MaterialTheme.typography.bodyLarge.copy(lineHeight=androidx.compose.ui.unit.TextUnit.Unspecified),
                textAlign=TextAlign.Center,maxLines=2,autoSize=TextAutoSize.StepBased(10.sp,19.sp))
        }
    }
}
