package com.maru.play

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

private val Brand = Color(0xFFFF3B5C)
private val ChipBg = Color(0xFF272727)

@Composable
fun AppRoot(vm: AppViewModel, inPip: Boolean, onPip: () -> Unit, onRotate: () -> Unit) {
    BackHandler(enabled = vm.showPlayer && !inPip) { vm.minimize() }
    BackHandler(enabled = !vm.showPlayer && vm.tab != 0) { vm.tab = 0 }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!inPip) MainShell(vm)
        if (vm.showPlayer) PlayerScreen(vm, inPip, onPip, onRotate)
    }
}

@Composable
fun MainShell(vm: AppViewModel) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Box(Modifier.weight(1f)) {
            when (vm.tab) {
                0 -> HomeTab(vm)
                1 -> SearchTab(vm)
                else -> LibraryTab(vm)
            }
        }
        if (!vm.showPlayer && vm.now != null) MiniBar(vm)
        BottomBar(vm)
    }
}

// ---------------------------------------------------------------- top bar

@Composable
fun LogoMark() {
    Box(
        Modifier.size(40.dp, 28.dp).clip(RoundedCornerShape(8.dp))
            .background(Brush.horizontalGradient(listOf(Brand, Color(0xFFFF7A45)))),
        contentAlignment = Alignment.Center
    ) {
        Icon(MaruIcons.Play, null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun BrandBar(onSearch: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LogoMark()
        Spacer(Modifier.width(8.dp))
        Text("MaruPlay", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.weight(1f))
        if (onSearch != null) {
            IconButton(onClick = onSearch) {
                Icon(MaruIcons.Search, "ค้นหา", tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- tabs

private const val TOP_ON_HOME = 5

@Composable
fun HomeTab(vm: AppViewModel) {
    LaunchedEffect(vm.showPlayer) { vm.refreshTop() }
    Column(Modifier.fillMaxSize()) {
        BrandBar { vm.tab = 1 }
        if (vm.top.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("ยังไม่มีวิดีโอที่ดู", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "ค้นหาแล้วเริ่มดู หน้านี้จะเรียงวิดีโอที่คุณดูบ่อยที่สุดให้เอง และแนะนำวิดีโอแนวเดียวกัน",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { vm.tab = 1 }) { Text("ไปค้นหา") }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionTitle("ดูบ่อยที่สุดของคุณ") }
                items(vm.top.take(TOP_ON_HOME), key = { "top" + it.url }) { v ->
                    VideoCard(v, { vm.removeFromHistory(v.url) }) { vm.open(v.url, v) }
                }
                if (vm.recs.isNotEmpty()) {
                    item { SectionTitle("แนะนำสำหรับคุณ") }
                    items(vm.recs, key = { "rec" + it.url }) { v ->
                        VideoCard(v, null) { vm.open(v.url, v) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, fontSize = 18.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp)
    )
}

@Composable
fun SearchTab(vm: AppViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (vm.results.isEmpty()) focus.requestFocus() }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = vm.query,
            onValueChange = { vm.query = it },
            modifier = Modifier.fillMaxWidth().padding(12.dp).focusRequester(focus),
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            placeholder = { Text("ค้นหา หรือวางลิงก์ YouTube") },
            leadingIcon = {
                Icon(MaruIcons.Search, null, modifier = Modifier.size(22.dp))
            },
            trailingIcon = {
                if (vm.query.isNotEmpty()) {
                    IconButton(onClick = { vm.query = "" }) {
                        Icon(MaruIcons.Close, "ล้าง", modifier = Modifier.size(20.dp))
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.search() })
        )
        FeedList(vm.results, vm.loading, vm.error, { vm.search() }, vm)
    }
}

@Composable
fun LibraryTab(vm: AppViewModel) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "ประวัติการดู", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (vm.history.isNotEmpty()) {
                TextButton(onClick = { vm.clearHistory() }) { Text("ล้างทั้งหมด") }
            }
        }
        if (vm.history.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("ยังไม่มีประวัติการดู", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            FeedList(vm.history, false, null, {}, vm)
        }
    }
}

@Composable
fun FeedList(
    items: List<VideoItem>, loading: Boolean, error: String?,
    onRetry: () -> Unit, vm: AppViewModel
) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            items(items, key = { it.url }) { v ->
                VideoCard(v, if (v.plays > 0) ({ vm.removeFromHistory(v.url) }) else null) {
                    vm.open(v.url, v)
                }
            }
        }
        if (loading && items.isEmpty()) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Brand)
        }
        if (error != null && items.isEmpty()) {
            Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(error, color = Brand, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onRetry) { Text("ลองอีกครั้ง") }
            }
        }
    }
}

@Composable
fun VideoCard(v: VideoItem, onRemove: (() -> Unit)?, onClick: () -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(bottom = 18.dp)) {
        Box {
            AsyncImage(
                model = v.thumb, contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16 / 9f).background(ChipBg)
            )
            if (v.duration > 0) {
                Text(
                    fmtDuration(v.duration), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color(0xCC000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 12.dp)) {
            if (v.avatar != null) {
                AsyncImage(
                    model = v.avatar, contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(ChipBg)
                )
            } else {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(Brand),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        v.uploader.take(1).uppercase(), fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    v.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontSize = 16.sp, lineHeight = 21.sp
                )
                Spacer(Modifier.height(2.dp))
                val sub = listOf(
                    v.uploader,
                    if (v.plays > 0) "คุณดูแล้ว ${v.plays} ครั้ง" else "",
                    if (v.views >= 0) "ดู ${fmtViews(v.views)} ครั้ง" else "",
                    v.date
                ).filter { it.isNotEmpty() }.joinToString(" · ")
                Text(
                    sub, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp)) {
                    Icon(MaruIcons.More, "เมนู", tint = Color.White, modifier = Modifier.size(22.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("แชร์ลิงก์") },
                        onClick = { menu = false; shareLink(ctx, v) }
                    )
                    if (onRemove != null) {
                        DropdownMenuItem(
                            text = { Text("ลบออกจากประวัติ") },
                            onClick = { menu = false; onRemove() }
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- bottom bar + mini player

@Composable
fun BottomBar(vm: AppViewModel) {
    Row(
        Modifier.fillMaxWidth().background(Color.Black).navigationBarsPadding()
            .padding(top = 8.dp, bottom = 6.dp)
    ) {
        NavItem(MaruIcons.Home, "หน้าแรก", vm.tab == 0) { vm.tab = 0 }
        NavItem(MaruIcons.Search, "ค้นหา", vm.tab == 1) { vm.tab = 1 }
        NavItem(MaruIcons.History, "ประวัติ", vm.tab == 2) { vm.tab = 2 }
    }
}

@Composable
fun RowScope.NavItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) Color.White else Color(0xFF9A9A9A)
    Column(
        Modifier.weight(1f).clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null, onClick = onClick
        ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            label, fontSize = 11.sp, color = tint,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
fun MiniBar(vm: AppViewModel) {
    val ctx = LocalContext.current
    val player = remember { PlayerHolder.get(ctx) }
    var playing by remember { mutableStateOf(player.isPlaying) }
    var progress by remember { mutableFloatStateOf(0f) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(player, playing) {
        do {
            val d = player.duration
            progress = if (d > 0) (player.currentPosition.toFloat() / d).coerceIn(0f, 1f) else 0f
            delay(500)
        } while (playing)
    }
    Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF2A2A2A)).clickable { vm.showPlayer = true }
        ) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = vm.now?.thumb, contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(46.dp).clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF444444))
                )
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(
                        vm.now?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold
                    )
                    Text(
                        vm.now?.uploader ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { if (playing) player.pause() else player.play() }) {
                    Icon(
                        if (playing) MaruIcons.Pause else MaruIcons.Play,
                        if (playing) "หยุด" else "เล่น", tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }
                IconButton(onClick = { vm.closeNow() }) {
                    Icon(MaruIcons.Close, "ปิด", tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Color.White, trackColor = Color(0x33FFFFFF)
            )
        }
    }
}

// ---------------------------------------------------------------- player

@Composable
fun PlayerScreen(vm: AppViewModel, inPip: Boolean, onPip: () -> Unit, onRotate: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember { PlayerHolder.get(ctx) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val full = landscape || inPip

    // Video is only decoded while the player screen is visible; elsewhere it is audio only.
    DisposableEffect(Unit) {
        PlayerHolder.setVideoEnabled(true)
        onDispose { PlayerHolder.setVideoEnabled(false) }
    }

    val view = LocalView.current
    LaunchedEffect(landscape) {
        val w = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val c = WindowCompat.getInsetsController(w, w.decorView)
        if (landscape) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else c.show(WindowInsetsCompat.Type.systemBars())
    }
    // Leaving the player in landscape must not leave the system bars hidden.
    DisposableEffect(Unit) {
        onDispose {
            (view.context as? Activity)?.window?.let { w ->
                WindowCompat.getInsetsController(w, w.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            if (full) Modifier.fillMaxSize()
            else Modifier.statusBarsPadding().fillMaxWidth().aspectRatio(16 / 9f)
        ) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        this.player = player
                        useController = false
                        keepScreenOn = true
                    }
                },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize()
            )
            if (!inPip) {
                PlayerControls(
                    player, Modifier.fillMaxSize(),
                    onMinimize = { vm.minimize() }, onPip = onPip, onRotate = onRotate
                )
            }
            if (vm.resolving) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Brand)
            val failure = vm.playError
            if (failure != null && !vm.resolving) {
                Column(
                    Modifier.align(Alignment.Center).padding(24.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000)).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(failure, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { vm.retry() }) { Text("ลองอีกครั้ง") }
                }
            }
        }
        if (!full) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                Text(
                    vm.now?.title ?: "กำลังโหลด…", fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold, lineHeight = 24.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    vm.now?.uploader ?: "", fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(
                            onClick = { menu = true },
                            enabled = vm.now?.heights?.isNotEmpty() == true
                        ) {
                            Text(if (vm.height > 0) "${vm.height}p" else "อัตโนมัติ")
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            (vm.now?.heights ?: emptyList()).reversed().forEach { h ->
                                DropdownMenuItem(
                                    text = { Text("${h}p") },
                                    onClick = { menu = false; vm.setQuality(h) }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    RotateButton(onRotate)
                    IconButton(onClick = onPip) {
                        Icon(MaruIcons.Pip, "ภาพในภาพ", tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}

/** Forces the other orientation; otherwise the app follows the device. Icon only. */
@Composable
fun RotateButton(onClick: () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    IconButton(onClick = onClick) {
        Icon(
            if (landscape) MaruIcons.Portrait else MaruIcons.Landscape,
            if (landscape) "แนวตั้ง" else "แนวนอน",
            tint = Color.White, modifier = Modifier.size(24.dp)
        )
    }
}

private fun shareLink(ctx: Context, v: VideoItem) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, v.title)
        .putExtra(Intent.EXTRA_TEXT, v.url)
    ctx.startActivity(Intent.createChooser(send, null))
}

@Composable
fun PlayerControls(
    player: Player, modifier: Modifier, onMinimize: () -> Unit, onPip: () -> Unit,
    onRotate: () -> Unit
) {
    var visible by remember { mutableStateOf(true) }
    var playing by remember { mutableStateOf(player.isPlaying) }
    var buffering by remember { mutableStateOf(player.playbackState == Player.STATE_BUFFERING) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var touch by remember { mutableIntStateOf(0) }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(player, visible) {
        while (visible) {
            if (!dragging) {
                pos = player.currentPosition
                dur = player.duration.coerceAtLeast(0L)
            }
            delay(250)
        }
    }
    LaunchedEffect(visible, playing, touch) {
        if (visible && playing) {
            delay(3000)
            visible = false
        }
    }

    Box(
        modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null
        ) { visible = !visible; touch++ }
    ) {
        AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color(0x77000000))) {
                Row(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onMinimize) {
                        Icon(MaruIcons.ChevronDown, "ย่อ", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onPip) {
                        Icon(MaruIcons.Pip, "ภาพในภาพ", tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(28.dp)
                ) {
                    IconButton(onClick = { player.seekBack(); touch++ }) {
                        Icon(MaruIcons.Rewind, "ย้อน 10 วิ", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    IconButton(
                        onClick = {
                            if (playing) player.pause() else {
                                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                                player.play()
                            }
                            touch++
                        },
                        modifier = Modifier.size(64.dp)
                    ) {
                        Icon(
                            if (playing) MaruIcons.Pause else MaruIcons.Play,
                            if (playing) "หยุด" else "เล่น", tint = Color.White,
                            modifier = Modifier.size(48.dp)
                        )
                    }
                    IconButton(onClick = { player.seekForward(); touch++ }) {
                        Icon(MaruIcons.Forward, "ข้าม 10 วิ", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp)) {
                    val shown = if (dragging) (dragValue * dur).toLong() else pos
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${fmtDuration(shown / 1000)} / ${fmtDuration(dur / 1000)}",
                            fontSize = 12.sp, color = Color.White, modifier = Modifier.weight(1f)
                        )
                        RotateButton { onRotate(); touch++ }
                    }
                    Slider(
                        value = if (dragging) dragValue
                        else if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                        onValueChange = { dragging = true; dragValue = it; touch++ },
                        onValueChangeFinished = {
                            player.seekTo((dragValue * dur).toLong())
                            dragging = false
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = Brand, activeTrackColor = Brand,
                            inactiveTrackColor = Color(0x55FFFFFF)
                        )
                    )
                }
            }
        }
        if (buffering) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        }
    }
}

fun fmtDuration(s: Long): String {
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun fmtViews(v: Long): String = when {
    v >= 1_000_000_000 -> "%.1fB".format(v / 1e9)
    v >= 1_000_000 -> "%.1fM".format(v / 1e6)
    v >= 1_000 -> "%.1fK".format(v / 1e3)
    else -> v.toString()
}
