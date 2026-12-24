package com.example.bleledcontroller

import android.Manifest
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

private val CockpitBg = Color(0xFF0A0B0E)
private val CockpitCard = Color(0xFF14161C)
private val CockpitCardAlt = Color(0xFF1C1F27)
private val CockpitBorder = Color(0xFF282C36)
private val AccentGold = Color(0xFFE5C491)
private val TextPrimary = Color(0xFFF3F6FA)
private val TextMuted = Color(0xFF8A92A2)

class MainActivity : ComponentActivity() {
    private lateinit var manager: LedBleManager
    private lateinit var prefs: LedPrefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = LedPrefs(this)
        manager = LedBleManager(this, prefs)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = CockpitBg,
                    surface = CockpitBg,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = CockpitBg
                ) {
                    ControllerScreen(manager, prefs)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        manager.release()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ControllerScreen(manager: LedBleManager, prefs: LedPrefs) {
    val statuses by manager.statuses.collectAsState()

    var activeTab by remember { mutableIntStateOf(0) }
    var selectedZone by remember { mutableStateOf("angel_eye") }

    val zoneSaved = remember(selectedZone) { prefs.loadZone(selectedZone) }
    var r by remember(selectedZone) { mutableIntStateOf(zoneSaved.r) }
    var g by remember(selectedZone) { mutableIntStateOf(zoneSaved.g) }
    var b by remember(selectedZone) { mutableIntStateOf(zoneSaved.b) }
    var brightness by remember(selectedZone) { mutableFloatStateOf(zoneSaved.brightness.toFloat()) }

    var customColors by remember { mutableStateOf(prefs.loadCustomColors()) }
    val slotBrightness = remember {
        mutableStateListOf(
            prefs.loadSlotBrightness(0, zoneSaved.brightness).toFloat(),
            prefs.loadSlotBrightness(1, zoneSaved.brightness).toFloat(),
            prefs.loadSlotBrightness(2, zoneSaved.brightness).toFloat(),
            prefs.loadSlotBrightness(3, zoneSaved.brightness).toFloat(),
            prefs.loadSlotBrightness(4, zoneSaved.brightness).toFloat()
        )
    }

    var showColorDialog by remember { mutableStateOf(false) }
    var saveTargetSlot by remember { mutableIntStateOf(0) }
    var selectedSlotIndex by remember { mutableStateOf<Int?>(null) }

    val activeColor = Color(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    val connectedCount = statuses.values.count { it == ConnState.CONNECTED }
    val totalCount = LedDeviceSpec.TARGETS.size

    val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) manager.startAutoConnect()
    }

    LaunchedEffect(Unit) {
        launcher.launch(perms)
    }

    val headlightZones = listOf(
        Triple("angel_eye", "イカリング", "Angel Eyes"),
        Triple("eyeline", "アイライン", "Eyeline LED"),
        Triple("all", "一括（全体）", "All Lights")
    )
    val interiorZones = listOf(
        Triple("interior", "車内照明", "Ambient / Starlight"),
        Triple("all", "一括（全体）", "All Lights")
    )
    val currentZones = if (activeTab == 0) headlightZones else interiorZones

    val zoneLabelsJa = mapOf(
        "all" to "一括",
        "eyeline" to "アイライン",
        "angel_eye" to "イカリング",
        "interior" to "車内照明"
    )

    val presets = listOf(
        "ホワイト" to Triple(255, 255, 255),
        "アンバー" to Triple(255, 165, 0),
        "レッド" to Triple(255, 0, 0),
        "パープル" to Triple(180, 0, 255),
        "ブルー" to Triple(40, 120, 255),
        "アイスブルー" to Triple(0, 210, 255)
    )

    if (showColorDialog) {
        val initSlotBright = slotBrightness.getOrElse(saveTargetSlot) { brightness }
        var dr by remember(saveTargetSlot) { mutableIntStateOf(r) }
        var dg by remember(saveTargetSlot) { mutableIntStateOf(g) }
        var db by remember(saveTargetSlot) { mutableIntStateOf(b) }
        var dBright by remember(saveTargetSlot) { mutableFloatStateOf(initSlotBright) }

        AlertDialog(
            onDismissRequest = { showColorDialog = false },
            containerColor = CockpitCard,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "カスタムカラー作成（スロット ${saveTargetSlot + 1}）",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        (0 until 5).forEach { idx ->
                            val isSelected = saveTargetSlot == idx
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) AccentGold.copy(alpha = 0.25f) else CockpitCardAlt)
                                    .border(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) AccentGold else CockpitBorder,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable { saveTargetSlot = idx }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "${idx + 1}",
                                    color = if (isSelected) TextPrimary else TextMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ColorWheelPicker(
                        r = dr, g = dg, b = db,
                        modifier = Modifier.size(210.dp),
                        onColorChanged = { nr, ng, nb -> dr = nr; dg = ng; db = nb },
                        onColorCommit = { nr, ng, nb -> dr = nr; dg = ng; db = nb }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        RgbBadge("R", dr, Color(0xFFE53935))
                        RgbBadge("G", dg, Color(0xFF43A047))
                        RgbBadge("B", db, Color(0xFF1E88E5))
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text("明るさ: ${dBright.toInt()}%", color = TextPrimary, fontSize = 12.sp)
                        Slider(
                            value = dBright,
                            onValueChange = { dBright = it },
                            valueRange = 0f..100f,
                            colors = SliderDefaults.colors(
                                thumbColor = Color(dr, dg, db),
                                activeTrackColor = Color(dr, dg, db),
                                inactiveTrackColor = CockpitBorder
                            )
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        r = dr; g = dg; b = db; brightness = dBright
                        if (saveTargetSlot in slotBrightness.indices) {
                            slotBrightness[saveTargetSlot] = dBright
                        }
                        selectedSlotIndex = saveTargetSlot
                        prefs.saveCustomColor(saveTargetSlot, dr, dg, db)
                        prefs.saveSlotBrightness(saveTargetSlot, dBright.toInt())
                        prefs.saveZone(selectedZone, dr, dg, db, dBright.toInt())
                        customColors = prefs.loadCustomColors()
                        manager.setZoneColor(selectedZone, dr, dg, db, dBright.toInt())
                        showColorDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentGold,
                        contentColor = Color.Black
                    )
                ) {
                    Text("保存して適用", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showColorDialog = false }) {
                    Text("キャンセル", color = TextMuted)
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CockpitBg)
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "E92 LIGHT",
                    color = TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(CockpitCard)
                        .border(1.dp, CockpitBorder, RoundedCornerShape(50))
                        .clickable { manager.startAutoConnect() }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (connectedCount > 0) Color(0xFF2EE67D) else Color(0xFF6B7280))
                    )
                    Text(
                        text = "$connectedCount/$totalCount 接続・再探索",
                        color = TextPrimary,
                        fontSize = 11.sp
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(CockpitCard)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf("ヘッドライト", "車内照明").forEachIndexed { idx, label ->
                    val isSelected = activeTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (isSelected) AccentGold else Color.Transparent)
                            .clickable {
                                activeTab = idx
                                selectedZone = if (idx == 0) "angel_eye" else "interior"
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (isSelected) Color.Black else TextMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .border(1.dp, CockpitBorder, RoundedCornerShape(18.dp))
            ) {
                Crossfade(targetState = activeTab, label = "car_visual") { tab ->
                    Image(
                        painter = painterResource(
                            id = if (tab == 0) R.drawable.ic_launcher else R.drawable.interior_bg
                        ),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (activeTab == 0) "EXTERIOR" else "INTERIOR",
                        color = TextPrimary.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        letterSpacing = 1.sp
                    )
                }
            }
        }

        items(currentZones) { (zoneId, title, sub) ->
            val saved = prefs.loadZone(zoneId)
            val isSelected = selectedZone == zoneId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(CockpitCard)
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) AccentGold else CockpitBorder,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .clickable { selectedZone = zoneId }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color(saved.r, saved.g, saved.b))
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    )
                    Column {
                        Text(title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(sub, color = TextMuted, fontSize = 11.sp)
                    }
                }
                Text(
                    text = "${saved.brightness}%",
                    color = if (isSelected) AccentGold else TextMuted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        item {
            val currentLabel = zoneLabelsJa[selectedZone] ?: "選択部位"
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(CockpitCard)
                    .border(1.dp, CockpitBorder, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(currentLabel, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(24.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(activeColor)
                            .border(1.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(6.dp))
                    )
                }

                ColorWheelPicker(
                    r = r, g = g, b = b,
                    modifier = Modifier.size(210.dp),
                    onColorChanged = { nr, ng, nb -> r = nr; g = ng; b = nb },
                    onColorCommit = { nr, ng, nb ->
                        r = nr; g = ng; b = nb
                        prefs.saveZone(selectedZone, nr, ng, nb, brightness.toInt())
                        manager.setZoneColor(selectedZone, nr, ng, nb, brightness.toInt())
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    presets.forEach { (_, rgb) ->
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(rgb.first, rgb.second, rgb.third))
                                .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                                .clickable {
                                    r = rgb.first; g = rgb.second; b = rgb.third
                                    prefs.saveZone(selectedZone, rgb.first, rgb.second, rgb.third, brightness.toInt())
                                    manager.setZoneColor(selectedZone, rgb.first, rgb.second, rgb.third, brightness.toInt())
                                }
                        )
                    }
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("明るさ (RGB比)", color = TextMuted, fontSize = 12.sp)
                        Text("${brightness.toInt()}%", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = brightness,
                        onValueChange = { brightness = it },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = AccentGold,
                            activeTrackColor = AccentGold,
                            inactiveTrackColor = CockpitBorder
                        ),
                        onValueChangeFinished = {
                            selectedSlotIndex?.let { idx ->
                                if (idx in slotBrightness.indices) {
                                    slotBrightness[idx] = brightness
                                    prefs.saveSlotBrightness(idx, brightness.toInt())
                                }
                            }
                            prefs.saveZone(selectedZone, r, g, b, brightness.toInt())
                            manager.setZoneColor(selectedZone, r, g, b, brightness.toInt())
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "RGB $r · $g · $b",
                        color = TextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    OutlinedButton(
                        onClick = {
                            prefs.saveZone("all", r, g, b, brightness.toInt())
                            manager.setZoneColor("all", r, g, b, brightness.toInt())
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = ButtonDefaults.outlinedButtonBorder.copy(
                            width = 1.dp,
                            brush = Brush.horizontalGradient(listOf(CockpitBorder, CockpitBorder))
                        )
                    ) {
                        Text("全ゾーンにコピー", color = TextPrimary, fontSize = 11.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { manager.setZonePower(selectedZone, true) },
                        modifier = Modifier.weight(1f).height(42.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AccentGold.copy(alpha = 0.22f),
                            contentColor = AccentGold
                        )
                    ) {
                        Text("$currentLabel ON", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Button(
                        onClick = { manager.setZonePower(selectedZone, false) },
                        modifier = Modifier.weight(1f).height(42.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CockpitCardAlt,
                            contentColor = TextMuted
                        )
                    ) {
                        Text("$currentLabel OFF", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(CockpitCard)
                    .border(1.dp, CockpitBorder, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("CUSTOM SLOTS", color = TextMuted, fontSize = 11.sp, letterSpacing = 1.2.sp)
                    Text("タップで色+明るさ適用 / 長押し・＋で保存", color = TextMuted, fontSize = 10.sp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    customColors.forEachIndexed { index, c ->
                        val slotBright = slotBrightness.getOrElse(index) { brightness }
                        val isSlotSelected = selectedSlotIndex == index
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(c.r, c.g, c.b))
                                    .border(
                                        width = if (isSlotSelected) 2.dp else 1.5.dp,
                                        color = if (isSlotSelected) AccentGold else Color.White.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            r = c.r; g = c.g; b = c.b
                                            brightness = slotBright
                                            selectedSlotIndex = index
                                            prefs.saveZone(selectedZone, c.r, c.g, c.b, slotBright.toInt())
                                            manager.setZoneColor(selectedZone, c.r, c.g, c.b, slotBright.toInt())
                                        },
                                        onLongClick = {
                                            saveTargetSlot = index
                                            showColorDialog = true
                                        }
                                    )
                            )
                            Text(
                                "${slotBright.toInt()}%",
                                color = if (isSlotSelected) AccentGold else TextMuted,
                                fontSize = 9.sp
                            )
                        }
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CockpitCardAlt)
                                .border(1.5.dp, TextMuted, RoundedCornerShape(12.dp))
                                .clickable { showColorDialog = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("+", color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Light)
                        }
                        Text("追加", color = TextMuted, fontSize = 9.sp)
                    }
                }
            }
        }

        item {
            Text(
                text = "DEVICE CHANNELS",
                color = TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.5.sp,
                modifier = Modifier.padding(top = 4.dp, start = 2.dp)
            )
        }

        items(LedDeviceSpec.TARGETS) { spec ->
            val st = statuses[spec.id] ?: ConnState.DISCONNECTED
            val dotColor = when (st) {
                ConnState.CONNECTED -> Color(0xFF2EE67D)
                ConnState.CONNECTING -> Color(0xFFFFC107)
                ConnState.DISCONNECTED -> Color(0xFF4B5563)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(CockpitCard)
                    .border(1.dp, CockpitBorder, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Column {
                        Text(spec.displayName, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("${spec.nameKeyword}  •  $st", color = TextMuted, fontSize = 11.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(CockpitCardAlt)
                            .border(1.dp, CockpitBorder, RoundedCornerShape(8.dp))
                            .clickable { manager.setSinglePower(spec, true) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("ON", color = Color(0xFF2EE67D), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(CockpitCardAlt)
                            .border(1.dp, CockpitBorder, RoundedCornerShape(8.dp))
                            .clickable { manager.setSinglePower(spec, false) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("OFF", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun RgbBadge(label: String, value: Int, badgeColor: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(badgeColor.copy(alpha = 0.22f))
            .border(1.dp, badgeColor.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(label, color = badgeColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(value.toString(), color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ColorWheelPicker(
    r: Int,
    g: Int,
    b: Int,
    modifier: Modifier = Modifier,
    onColorChanged: (Int, Int, Int) -> Unit,
    onColorCommit: (Int, Int, Int) -> Unit
) {
    val hsv = remember(r, g, b) {
        FloatArray(3).also { AndroidColor.RGBToHSV(r, g, b, it) }
    }
    val hueColors = remember {
        listOf(
            Color(0xFFFF0000),
            Color(0xFFFFFF00),
            Color(0xFF00FF00),
            Color(0xFF00FFFF),
            Color(0xFF0000FF),
            Color(0xFFFF00FF),
            Color(0xFFFF0000)
        )
    }

    fun pickColorAt(pos: Offset, width: Float, height: Float): Triple<Int, Int, Int> {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy)
        val dx = pos.x - cx
        val dy = pos.y - cy
        val dist = sqrt(dx * dx + dy * dy).coerceAtMost(radius)
        val angleRad = atan2(dy, dx)
        var angleDeg = Math.toDegrees(angleRad.toDouble()).toFloat()
        if (angleDeg < 0f) angleDeg += 360f
        val sat = (dist / radius).coerceIn(0f, 1f)
        val cInt = AndroidColor.HSVToColor(floatArrayOf(angleDeg, sat, 1f))
        return Triple(AndroidColor.red(cInt), AndroidColor.green(cInt), AndroidColor.blue(cInt))
    }

    var latestColor by remember { mutableStateOf(Triple(r, g, b)) }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val picked = pickColorAt(offset, size.width.toFloat(), size.height.toFloat())
                        latestColor = picked
                        onColorCommit(picked.first, picked.second, picked.third)
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragEnd = {
                            onColorCommit(latestColor.first, latestColor.second, latestColor.third)
                        }
                    ) { change, _ ->
                        change.consume()
                        val picked = pickColorAt(change.position, size.width.toFloat(), size.height.toFloat())
                        latestColor = picked
                        onColorChanged(picked.first, picked.second, picked.third)
                    }
                }
        ) {
            val radius = min(size.width, size.height) / 2f
            val center = Offset(size.width / 2f, size.height / 2f)

            drawCircle(
                brush = Brush.sweepGradient(hueColors, center = center),
                radius = radius,
                center = center
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White, Color.Transparent),
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )

            val angleRad = Math.toRadians(hsv[0].toDouble())
            val dist = hsv[1] * radius
            val px = center.x + (cos(angleRad) * dist).toFloat()
            val py = center.y + (sin(angleRad) * dist).toFloat()

            drawCircle(
                color = Color.Black,
                radius = 11f,
                center = Offset(px, py),
                style = Stroke(width = 3f)
            )
            drawLine(
                color = Color.Black,
                start = Offset(px - 16f, py),
                end = Offset(px + 16f, py),
                strokeWidth = 2.5f
            )
            drawLine(
                color = Color.Black,
                start = Offset(px, py - 16f),
                end = Offset(px, py + 16f),
                strokeWidth = 2.5f
            )
        }
    }
}
