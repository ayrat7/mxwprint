package com.example.mxwprint

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.star
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------- Уведомления в углу (как достижения в Minecraft) ----------

enum class ToastKind(val icon: String, val color: Color) {
    INFO("ℹ️", Color(0xFF42A5F5)),
    OK("✅", Color(0xFF66BB6A)),
    WARN("⚠️", Color(0xFFFFA726)),
    ERROR("⛔", Color(0xFFEF5350)),
}

data class ToastMsg(val id: Long, val title: String, val text: String, val kind: ToastKind)

class ToastState {
    val items = mutableStateListOf<ToastMsg>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var next = 0L

    fun show(title: String, text: String = "", kind: ToastKind = ToastKind.INFO) {
        scope.launch {
            val m = ToastMsg(next++, title, text, kind)
            items.add(m)
            if (items.size > 4) items.removeAt(0)
            delay(4600)
            items.remove(m)
        }
    }
}

@Composable
fun ToastHost(state: ToastState, modifier: Modifier = Modifier) {
    Column(
        modifier.statusBarsPadding().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.End,
    ) {
        state.items.forEach { m -> key(m.id) { ToastCard(m) } }
    }
}

@Composable
private fun ToastCard(m: ToastMsg) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true; delay(3900); visible = false }
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(tween(350)) { it } + fadeIn(tween(350)),
        exit = slideOutHorizontally(tween(350)) { it } + fadeOut(tween(350)),
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF2B2B2B),
            shadowElevation = 6.dp,
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.width(5.dp).fillMaxHeight().background(m.kind.color))
                Row(
                    Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(m.kind.icon, fontSize = 22.sp)
                    Column {
                        Text(m.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        if (m.text.isNotBlank()) Text(m.text, color = Color(0xFFCCCCCC), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

// ---------- Крутящаяся фигура, меняющая форму (как Loading indicator в Material 3 Expressive) ----------

@Composable
fun MorphLoader(modifier: Modifier = Modifier, size: Dp = 96.dp, color: Color = MaterialTheme.colorScheme.primary) {
    val morphs = remember {
        val shapes = listOf(
            RoundedPolygon(3, rounding = CornerRounding(0.25f)),
            RoundedPolygon(4, rounding = CornerRounding(0.3f)),
            RoundedPolygon.star(6, innerRadius = 0.7f, rounding = CornerRounding(0.25f)),
            RoundedPolygon.circle(8),
            RoundedPolygon.star(8, innerRadius = 0.82f, rounding = CornerRounding(0.4f)),
            RoundedPolygon(5, rounding = CornerRounding(0.3f)),
        )
        shapes.indices.map { Morph(shapes[it], shapes[(it + 1) % shapes.size]) }
    }
    var idx by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            progress.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
            idx = (idx + 1) % morphs.size
            progress.snapTo(0f)
            delay(120)
        }
    }
    val rot by rememberInfiniteTransition(label = "rot").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing), RepeatMode.Restart),
        label = "rotAngle",
    )
    Canvas(modifier.size(size).rotate(rot)) {
        val cubics = morphs[idx].asCubics(progress.value)
        val path = Path()
        if (cubics.isNotEmpty()) {
            path.moveTo(cubics.first().anchor0X, cubics.first().anchor0Y)
            for (c in cubics) path.cubicTo(c.control0X, c.control0Y, c.control1X, c.control1Y, c.anchor1X, c.anchor1Y)
            path.close()
        }
        val s = this.size.minDimension / 2f * 0.85f
        translate(this.size.width / 2f, this.size.height / 2f) {
            scale(s, s, pivot = Offset.Zero) { drawPath(path, color) }
        }
    }
}
