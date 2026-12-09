package com.example.opennanoor.airpods

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

private enum class FindTarget(val label: String) { CASE("CASE"), LEFT("LEFT"), RIGHT("RIGHT") }

/** Rough metres from signal strength: -59 dBm is about 1 m, and it falls off roughly 25 dB per decade. */
fun estimateMetres(smoothedDbm: Double, ref1m: Int = -59): Double = 10.0.pow((ref1m - smoothedDbm) / 22.0)

/** Honest precision: signal-based distance is only good to about half a metre up close, a few metres far out. */
private fun roundDistance(m: Double): String = when {
    m < 0.5 -> "<0.5"
    m < 5 -> "%.1f".format(Math.round(m * 2) / 2.0)
    m < 30 -> "%.0f".format(Math.round(m).toDouble())
    else -> "30+"
}

/** Geiger-counter beep + buzz on the phone; faster the higher [level] (0..1). */
@Composable
fun GeigerBeep(active: Boolean, level: Float) {
    val ctx = LocalContext.current
    LaunchedEffect(active, level) {
        if (!active) return@LaunchedEffect
        val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
        val vib = ctx.getSystemService(Vibrator::class.java)
        try {
            while (true) {
                if ((com.example.opennanoor.service.AirPodsMonitor.status.value?.inEarCount ?: 0) == 0) {
                    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 40)
                }
                vib?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
                delay((1400 - 1280 * level).toLong())
            }
        } finally {
            tone.release()
        }
    }
}

/**
 * Full-screen Geiger-counter style finder. The LCD shows the estimated distance; CASE / LEFT /
 * RIGHT pick what you're hunting for and CHOOSE starts / stops the search. The centre button exits.
 */
@Composable
fun FinderScreen(rssiRecent: List<Int>, filteredDbm: Double?, locked: Boolean, signalSeq: Int, connected: Boolean, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    // Direction: file each new reading under the compass heading it was taken at.
    val heading by rememberHeading()
    val direction = remember { DirectionFinder() }
    var dirResult by remember { mutableStateOf<DirectionFinder.Result?>(null) }
    LaunchedEffect(signalSeq) {
        val h = heading
        val r = rssiRecent.lastOrNull()
        if (h != null && r != null && signalSeq > 0) {
            val now = System.currentTimeMillis()
            direction.add(h, r, now)
            dirResult = direction.result(now)
        }
    }

    var target by remember { mutableStateOf(FindTarget.CASE) }
    var running by remember { mutableStateOf(false) }
    var loudJob by remember { mutableStateOf<Job?>(null) }
    var confirmSide by remember { mutableStateOf<BeepSide?>(null) }

    val smoothed = filteredDbm ?: Double.NaN
    // While the AirPods are connected they stop broadcasting, so anything we still hear is some
    // other device and would show a bogus distance.
    val ownSignal = !connected || (!smoothed.isNaN() && smoothed > -75)
    val hasSignal = locked && !smoothed.isNaN() && ownSignal
    val rawMetres = if (hasSignal) estimateMetres(smoothed, Prefs.finderRef1m(ctx)) else null
    // Glide toward the new estimate instead of jumping, so the LCD doesn't flicker 1 m -> 11 m.
    var shown by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(rawMetres) {
        shown = when {
            rawMetres == null -> null
            shown == null -> rawMetres
            else -> shown!! + 0.3 * (rawMetres - shown!!)
        }
    }
    val metres = shown
    val level = if (hasSignal) ((smoothed + 90) / 60).coerceIn(0.0, 1.0).toFloat() else 0f

    // The loud bud beep covers LEFT/RIGHT when the pods are connected; otherwise the phone ticks.
    val loudPossible = connected && target != FindTarget.CASE
    GeigerBeep(active = running && hasSignal && !(loudPossible && loudJob != null), level = level)

    fun stop() {
        running = false
        loudJob?.cancel()
        loudJob = null
    }

    confirmSide?.let { side ->
        AlertDialog(
            onDismissRequest = { confirmSide = null },
            title = { Text("Very loud!") },
            text = { Text("The ${side.name.lowercase()} bud will play a loud tone at maximum volume. Make sure the AirPods are NOT in your ears. It stops after 30 seconds, or when you press CHOOSE again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSide = null
                    running = true
                    loudJob = scope.launchBeep(ctx, side) { played ->
                        loudJob = null
                        if (!played) Toast.makeText(ctx, "No beep: the AirPods aren't the active audio output, or a bud is in an ear.", Toast.LENGTH_LONG).show()
                    }
                }) { Text("Play") }
            },
            dismissButton = { TextButton(onClick = { confirmSide = null }) { Text("Cancel") } },
        )
    }

    fun onChoose() {
        if (running) { stop(); return }
        if (loudPossible) {
            confirmSide = if (target == FindTarget.LEFT) BeepSide.LEFT else BeepSide.RIGHT
        } else {
            if (target != FindTarget.CASE) {
                Toast.makeText(ctx, "AirPods not connected: tracking by signal only", Toast.LENGTH_SHORT).show()
            }
            running = true
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0E1013)), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .padding(20.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(36.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF2358B5), Color(0xFF173E85))))
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // LCD
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFBCC3B4))
                    .border(3.dp, Color(0xFF8A9082), RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(target.label, color = Color(0xFF2B2E28), fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(if (running) "SEARCHING" else "STANDBY", color = Color(0xFF2B2E28), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.End) {
                        Text(
                            metres?.let { roundDistance(it) } ?: "--.-",
                            color = Color(0xFF1F221C), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 72.sp,
                        )
                        Text(" m", color = Color(0xFF1F221C), fontFamily = FontFamily.Monospace, fontSize = 26.sp, modifier = Modifier.padding(bottom = 12.dp))
                    }
                    // direction arrow
                    val dr = dirResult
                    val h = heading
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.size(56.dp)) {
                            val c = Offset(size.width / 2, size.height / 2)
                            drawCircle(Color(0xFF2B2E28), size.width / 2 - 2.dp.toPx(), c, style = Stroke(2.dp.toPx()))
                            if (dr != null && h != null && dr.contrastDb >= 4) {
                                val a = Math.toRadians((dr.bearingDeg - h).toDouble())
                                val len = size.width / 2 - 8.dp.toPx()
                                val tip = Offset(c.x + (len * kotlin.math.sin(a)).toFloat(), c.y - (len * kotlin.math.cos(a)).toFloat())
                                drawLine(Color(0xFF1F221C), c, tip, 5.dp.toPx())
                                drawCircle(Color(0xFF1F221C), 7.dp.toPx(), tip)
                            }
                        }
                        Text(
                            when {
                                h == null -> "  NO COMPASS"
                                dr == null -> "  TURN SLOWLY ON THE SPOT"
                                dr.contrastDb < 4 -> "  NO CLEAR DIRECTION YET"
                                else -> "  THIS WAY"
                            },
                            color = Color(0xFF2B2E28), fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        )
                    }
                    // signal bar
                    Box(Modifier.fillMaxWidth().height(10.dp).border(2.dp, Color(0xFF2B2E28))) {
                        Box(Modifier.fillMaxWidth(level).height(10.dp).background(Color(0xFF2B2E28)))
                    }
                    Text(
                        when {
                            hasSignal -> "${smoothed.toInt()} dBm  ·  estimate"
                            connected -> "CONNECTED - NO BROADCAST. USE LEFT/RIGHT BEEP"
                            !locked && Prefs.podFingerprint(ctx) != null -> "LISTENING FOR YOUR AIRPODS..."
                            !locked -> "LISTENING... CONNECT AIRPODS ONCE SO I KNOW THEM"
                            else -> "NO SIGNAL - WALK AROUND"
                        },
                        color = Color(0xFF2B2E28), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    )
                }
            }

            Text("AIRPODS", color = Color(0xFFFFD21F), fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            Text("Finder", color = Color.White, fontSize = 34.sp, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Bold)

            // Button pad
            val yellow = Color(0xFFFFD21F)
            Box(
                Modifier
                    .size(290.dp)
                    .pointerInput(target, running, connected) {
                        detectTapGestures { p ->
                            val c = Offset(size.width / 2f, size.height / 2f)
                            val dx = p.x - c.x
                            val dy = p.y - c.y
                            val r = hypot(dx, dy)
                            when {
                                r > size.width / 2f -> {}
                                r < size.width * 0.14f -> onClose()
                                else -> {
                                    val a = Math.toDegrees(atan2(dy, dx).toDouble())
                                    when {
                                        a >= -135 && a < -45 -> onChoose()
                                        a >= -45 && a < 45 -> { if (running) stop(); target = FindTarget.RIGHT }
                                        a >= 45 && a < 135 -> { if (running) stop(); target = FindTarget.CASE }
                                        else -> { if (running) stop(); target = FindTarget.LEFT }
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val base = Color(0xFF1B3F86)
                    val hi = Color(0xFF3F7BE0)
                    val sel = Color(0xFF4F8CF0)
                    fun wedge(start: Float, color: Color) =
                        drawArc(color, start, 90f, true, Offset.Zero, Size(size.width, size.height))
                    wedge(-135f, if (running) Color(0xFFD94A3A) else hi) // top: CHOOSE
                    wedge(-45f, if (target == FindTarget.RIGHT) sel else base)
                    wedge(45f, if (target == FindTarget.CASE) sel else base)
                    wedge(135f, if (target == FindTarget.LEFT) sel else base)
                    // dividers + ring
                    val c = Offset(size.width / 2, size.height / 2)
                    val rad = size.width / 2
                    for (deg in listOf(-135.0, -45.0, 45.0, 135.0)) {
                        val rr = Math.toRadians(deg)
                        drawLine(yellow, c, Offset(c.x + (rad * kotlin.math.cos(rr)).toFloat(), c.y + (rad * kotlin.math.sin(rr)).toFloat()), 4.dp.toPx())
                    }
                    drawCircle(yellow, rad - 2.dp.toPx(), c, style = Stroke(5.dp.toPx()))
                    drawCircle(Color(0xFF10234F), size.width * 0.14f, c)
                    drawCircle(yellow, size.width * 0.14f, c, style = Stroke(4.dp.toPx()))
                }
                PadLabel("CHOOSE", if (running) "STOP" else null, Alignment.TopCenter, Modifier.padding(top = 38.dp))
                PadLabel("CASE", null, Alignment.BottomCenter, Modifier.padding(bottom = 38.dp))
                PadLabel("LEFT", null, Alignment.CenterStart, Modifier.padding(start = 22.dp))
                PadLabel("RIGHT", null, Alignment.CenterEnd, Modifier.padding(end = 18.dp))
                Text("✕", color = yellow, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun BoxScope.PadLabel(text: String, sub: String?, align: Alignment, mod: Modifier) {
    Column(Modifier.align(align).then(mod), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(sub ?: text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
    }
}
