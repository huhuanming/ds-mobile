package com.dsmobile.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dsmobile.app.model.BotItem
import com.dsmobile.app.model.DSColors
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

@Serializable
data class DSCharacterPaint(
    val d: String,
    val fill: String,
    val opacity: Double = 1.0,
)

@Serializable
data class DSCharacterDef(
    val label: String,
    val body: String,
    val paints: List<DSCharacterPaint> = emptyList(),
    val eyes: List<List<Double>> = emptyList(),
)

object DSCharacterPack {
    private val defaultShapes = listOf(
        "star", "moon", "cloud", "octopus", "spark", "bear", "puppy", "sprout",
        "bloom", "squircle", "gumdrop", "peanut", "bunny", "kitty", "acorn",
    )
    private val defaultColors = listOf(
        "red", "orange", "yellow", "green", "cyan", "blue", "violet", "magenta",
    )
    private val shapeAliases = mapOf(
        "zed" to "bear", "wave" to "octopus", "hex" to "bloom", "cushion" to "squircle",
        "dolphin" to "whale", "turtle" to "acorn", "crab" to "octopus", "puffer" to "cloud",
        "jelly" to "octopus", "starfish" to "star", "seahorse" to "whale",
    )

    private val json = Json { ignoreUnknownKeys = true }
    private var definitions: Map<String, DSCharacterDef> = emptyMap()
    private val pathCache = HashMap<String, Path>()

    fun ensureLoaded(context: Context) {
        if (definitions.isNotEmpty()) return
        runCatching {
            val text = context.assets.open("DSBotCharacters.json").bufferedReader().use { it.readText() }
            definitions = json.decodeFromString(text)
        }
    }

    fun get(shapeId: String): DSCharacterDef? = definitions[shapeId] ?: definitions["gumdrop"]

    fun resolveShape(explicit: String?, botId: String, isMain: Boolean): String {
        val raw = explicit?.lowercase().orEmpty()
        if (raw.isNotEmpty()) {
            val mapped = shapeAliases[raw] ?: raw
            if (definitions.containsKey(mapped)) return mapped
        }
        if (isMain) return "whale"
        return defaultShape(botId)
    }

    fun resolveColor(explicit: String?, botId: String, isMain: Boolean): String {
        if (!explicit.isNullOrEmpty()) return explicit
        if (isMain) return "deepseek"
        return defaultColor(botId)
    }

    /** Exact port of ds-bot fnv1a(text) */
    fun fnv1a(text: String): UInt {
        var value = 2166136261u
        for (ch in text) {
            value = (value xor ch.code.toUInt()) * 16777619u
        }
        return value
    }

    /** Exact port of ds-bot defaultColor(id) */
    fun defaultColor(id: String): String {
        val t2 = (fnv1a(id).toInt() + 1831565813)
        var n = (t2 xor (t2 ushr 15)) * (1 or t2)
        n = (n + ((n xor (n ushr 7)) * (61 or n))) xor n
        val finalU = (n xor (n ushr 14)).toUInt()
        val idx = floor(finalU.toDouble() / 4294967296.0 * defaultColors.size).toInt()
            .coerceIn(0, defaultColors.lastIndex)
        return defaultColors[idx]
    }

    /** Exact port of ds-bot defaultShape(id) */
    fun defaultShape(id: String): String {
        var v = fnv1a(id).toInt()
        v = (v xor (v ushr 16)) * 73244475
        v = (v xor (v ushr 13)) * 3266489909L.toInt()
        val u = (v xor (v ushr 16)).toUInt()
        return defaultShapes[(u % defaultShapes.size.toUInt()).toInt()]
    }

    fun parsedPath(svgD: String): Path {
        return pathCache.getOrPut(svgD) { parseSvgPath(svgD) }
    }

    private fun parseSvgPath(d: String): Path {
        val path = Path().apply { fillType = PathFillType.EvenOdd }
        val n = d.length
        var i = 0
        var cx = 0f
        var cy = 0f
        var sx = 0f
        var sy = 0f
        var cmd = '\u0000'

        fun skipSep() {
            while (i < n && (d[i] == ' ' || d[i] == ',' || d[i] == '\t' || d[i] == '\n' || d[i] == '\r')) i++
        }

        fun readFloat(): Float? {
            skipSep()
            if (i >= n) return null
            val start = i
            if (d[i] == '-' || d[i] == '+') i++
            var hasDigit = false
            while (i < n && d[i] in '0'..'9') { i++; hasDigit = true }
            if (i < n && d[i] == '.') {
                i++
                while (i < n && d[i] in '0'..'9') { i++; hasDigit = true }
            }
            if (!hasDigit) { i = start; return null }
            return d.substring(start, i).toFloatOrNull()
        }

        while (i < n) {
            skipSep()
            if (i >= n) break
            val ch = d[i]
            if (ch in 'A'..'Z' || ch in 'a'..'z') {
                cmd = ch
                i++
                if (cmd == 'Z' || cmd == 'z') {
                    path.close()
                    cx = sx; cy = sy
                    cmd = '\u0000'
                }
                continue
            }
            val x = readFloat()
            val y = readFloat()
            if (x == null || y == null) { i++; continue }
            when (cmd) {
                'M' -> { cx = x; cy = y; sx = x; sy = y; path.moveTo(cx, cy); cmd = 'L' }
                'm' -> { cx += x; cy += y; sx = cx; sy = cy; path.moveTo(cx, cy); cmd = 'l' }
                'L' -> { cx = x; cy = y; path.lineTo(cx, cy) }
                'l' -> { cx += x; cy += y; path.lineTo(cx, cy) }
            }
        }
        return path
    }
}

@Composable
fun DSBotCharacterView(
    shapeId: String,
    colorName: String,
    seed: String,
    size: Dp = 40.dp,
    isWorking: Boolean = false,
    animate: Boolean = true,
) {
    val context = LocalContext.current
    DSCharacterPack.ensureLoaded(context)
    val dark = isSystemInDarkTheme()
    val phaseOffset = remember(seed) { (DSCharacterPack.fnv1a(seed) % 1000u).toDouble() / 1000.0 * 6.0 }
    var timeSec by remember { mutableDoubleStateOf(0.0) }

    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        val startNs = System.nanoTime()
        while (true) {
            timeSec = (System.nanoTime() - startNs) / 1_000_000_000.0
            delay(33L) // ~30fps smooth animation
        }
    }

    val def = DSCharacterPack.get(shapeId)
    val t = timeSec + phaseOffset

    val speed = if (isWorking) 5.2 else 1.9
    val bobY = if (animate) sin(t * speed) * (if (isWorking) 2.4 else 1.1) else 0.0
    val tiltDeg = if (animate) cos(t * speed * 0.7) * (if (isWorking) 4.5 else 1.6) else 0.0
    val scaleY = if (animate) 1.0 + sin(t * speed * 2.0) * (if (isWorking) 0.035 else 0.012) else 1.0

    // Blink + occasional double-blink
    val blinkPeriod = 4.2
    val cycle = t % blinkPeriod
    val isBlink = cycle > blinkPeriod - 0.15 ||
        (((t / blinkPeriod).toInt() % 3 == 0) && cycle > blinkPeriod - 0.42 && cycle < blinkPeriod - 0.28)
    val eyeScaleY = if (animate && isBlink) 0.12f else 1.0f

    // Smooth eye gaze / look-around
    val gazeTargets = remember {
        listOf(
            0.0 to 0.0, 3.4 to -0.6, -3.2 to 0.4, 2.2 to -2.0,
            0.0 to 0.0, -2.6 to -1.4, 3.0 to 1.2,
        )
    }
    val slotDur = if (isWorking) 1.35 else 2.6
    val rawSlot = t / slotDur
    val slotIdx = floor(rawSlot).toInt()
    val frac = rawSlot - floor(rawSlot)
    val prev = gazeTargets[((slotIdx % gazeTargets.size) + gazeTargets.size) % gazeTargets.size]
    val next = gazeTargets[(((slotIdx + 1) % gazeTargets.size) + gazeTargets.size) % gazeTargets.size]
    val movePhase = ((frac - 0.78) / 0.22).coerceIn(0.0, 1.0)
    val eased = if (movePhase < 0.5) 4.0 * movePhase.pow(3) else 1.0 - (-2.0 * movePhase + 2.0).pow(3) / 2.0
    val eyeDX = if (animate) (prev.first + (next.first - prev.first) * eased).toFloat() else 0f
    val eyeDY = if (animate) (prev.second + (next.second - prev.second) * eased).toFloat() else 0f

    Canvas(modifier = Modifier.size(size)) {
        if (def == null) return@Canvas
        val sc = minOf(this.size.width, this.size.height) / 100f
        translate(left = this.size.width / 2f, top = this.size.height / 2f + (bobY * sc).toFloat()) {
            rotate(degrees = tiltDeg.toFloat(), pivot = Offset.Zero) {
                scale(scaleX = sc, scaleY = (sc * scaleY).toFloat(), pivot = Offset.Zero) {
                    translate(left = -50f, top = -50f) {
                        val bodyPath = DSCharacterPack.parsedPath(def.body)
                        if (colorName.equals("aurora", ignoreCase = true)) {
                            drawPath(
                                path = bodyPath,
                                brush = Brush.linearGradient(
                                    colors = listOf(Color(0xFFA4FFB0), Color(0xFF00F0E4), Color(0xFF2E9EF7)),
                                    start = Offset(18f, 10f),
                                    end = Offset(78f, 92f),
                                ),
                            )
                        } else {
                            drawPath(path = bodyPath, color = DSColors.ink(colorName, dark))
                        }

                        for (layer in def.paints) {
                            val lp = DSCharacterPack.parsedPath(layer.d)
                            val c = if (layer.fill.equals("#fff", true) || layer.fill.equals("#ffffff", true)) {
                                Color.White
                            } else DSColors.ink(layer.fill, dark)
                            drawPath(path = lp, color = c.copy(alpha = layer.opacity.toFloat()))
                        }

                        val eyeColor = if (dark) Color(0xFF181A1F) else Color(0xFF1E2026)
                        for (eye in def.eyes) {
                            if (eye.size < 5) continue
                            val cx = eye[0].toFloat() + eyeDX
                            val cy = eye[1].toFloat() + eyeDY
                            val w = eye[2].toFloat()
                            val h = eye[3].toFloat()
                            val tilt = eye[4].toFloat()
                            translate(left = cx, top = cy) {
                                rotate(degrees = tilt, pivot = Offset.Zero) {
                                    scale(scaleX = 1f, scaleY = eyeScaleY, pivot = Offset.Zero) {
                                        drawRoundRect(
                                            color = eyeColor,
                                            topLeft = Offset(-w / 2f, -h / 2f),
                                            size = Size(w, h),
                                            cornerRadius = CornerRadius(w / 2f, w / 2f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BotAvatarView(
    bot: BotItem,
    avatarBitmap: Bitmap?,
    size: Dp = 40.dp,
    showMainStar: Boolean = false,
    showWorkingDot: Boolean = false,
    animate: Boolean = true,
) {
    val context = LocalContext.current
    DSCharacterPack.ensureLoaded(context)
    val shape = DSCharacterPack.resolveShape(bot.avatarShape, bot.id, bot.isMain)
    val color = DSCharacterPack.resolveColor(bot.colorHex, bot.id, bot.isMain)

    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        if (avatarBitmap != null) {
            Image(
                bitmap = avatarBitmap.asImageBitmap(),
                contentDescription = bot.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape),
            )
        } else {
            DSBotCharacterView(
                shapeId = shape,
                colorName = color,
                seed = bot.id,
                size = size,
                isWorking = bot.isWorking,
                animate = animate,
            )
        }

        if (showMainStar && bot.isMain) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = "Main",
                tint = DSColors.StarGold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 3.dp, y = 3.dp)
                    .size(maxOf(14.dp, size * 0.28f)),
            )
        } else if (showWorkingDot && bot.isWorking) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(maxOf(10.dp, size * 0.24f))
                    .clip(CircleShape)
                    .background(DSColors.Green)
                    .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
    }
}

@Composable
fun RoomAvatarGridView(
    memberIds: List<String>,
    allBots: List<BotItem>,
    avatars: Map<String, Bitmap>,
    size: Dp = 40.dp,
) {
    val members = memberIds.mapNotNull { id -> allBots.firstOrNull { it.id == id } }.take(4)
    if (members.isEmpty()) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(11.dp))
                .background(DSColors.ink("violet").copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Groups, contentDescription = null, tint = DSColors.ink("violet"))
        }
    } else {
        val cell = size * 0.46f
        Column(
            modifier = Modifier.size(size),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                MiniCell(members.getOrNull(0), avatars, cell)
                MiniCell(members.getOrNull(1), avatars, cell)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                MiniCell(members.getOrNull(2), avatars, cell)
                MiniCell(members.getOrNull(3), avatars, cell)
            }
        }
    }
}

@Composable
private fun MiniCell(bot: BotItem?, avatars: Map<String, Bitmap>, size: Dp) {
    if (bot != null) {
        BotAvatarView(bot = bot, avatarBitmap = bot.avatarRef?.let { avatars[it] }, size = size, animate = false)
    } else {
        Spacer(Modifier.size(size))
    }
}
