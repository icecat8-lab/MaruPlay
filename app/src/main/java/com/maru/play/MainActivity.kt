package com.maru.play

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val inPip = mutableStateOf(false)

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        if (savedInstanceState == null) handleIntent(intent)

        setContent {
            MaruTheme { AppRoot(vm, inPip.value) { enterPip() } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val text = when (i?.action) {
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> i.dataString
            else -> null
        } ?: return
        Regex("https?://\\S+").find(text)?.value?.let { vm.open(it) }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= 26) {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
            )
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (vm.showPlayer && PlayerHolder.isPlaying) enterPip()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean, newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
    }
}

@Composable
fun MaruTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFFFF3B5C),
            background = Color.Black,
            surface = Color.Black,
            surfaceVariant = Color(0xFF1A1A1A),
            onBackground = Color.White,
            onSurface = Color.White,
            onSurfaceVariant = Color(0xFFB0B0B0)
        ),
        content = content
    )
}

@Composable
fun AppRoot(vm: AppViewModel, inPip: Boolean, onPip: () -> Unit) {
    BackHandler(enabled = vm.showPlayer && !inPip) { vm.showPlayer = false }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!inPip) SearchScreen(vm)
        if (vm.showPlayer) PlayerScreen(vm, inPip, onPip)
    }
}

@Composable
fun SearchScreen(vm: AppViewModel) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        OutlinedTextField(
            value = vm.query,
            onValueChange = { vm.query = it },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            singleLine = true,
            placeholder = { Text("ค้นหา หรือวางลิงก์ YouTube") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.search() })
        )
        if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        vm.error?.let {
            Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(12.dp))
        }
        LazyColumn(Modifier.weight(1f)) {
            items(vm.results) { v ->
                Column(Modifier.fillMaxWidth().clickable { vm.open(v.url) }.padding(bottom = 14.dp)) {
                    Box {
                        AsyncImage(
                            model = v.thumb, contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().aspectRatio(16 / 9f)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        )
                        if (v.duration > 0) Text(
                            fmtDuration(v.duration),
                            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Text(
                        v.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                    Text(
                        listOf(v.uploader, if (v.views >= 0) "${fmtViews(v.views)} ครั้ง" else "")
                            .filter { it.isNotEmpty() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }
        }
        if (!vm.showPlayer && vm.now != null) MiniBar(vm)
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
    LaunchedEffect(player) {
        while (true) {
            val d = player.duration
            progress = if (d > 0) (player.currentPosition.toFloat() / d).coerceIn(0f, 1f) else 0f
            delay(500)
        }
    }
    Box(Modifier.navigationBarsPadding().padding(8.dp)) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF2A2A2A))
                .clickable { vm.showPlayer = true }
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
                TextButton(onClick = { if (playing) player.pause() else player.play() }) {
                    Text(if (playing) "\u23F8" else "\u25B6", fontSize = 22.sp, color = Color.White)
                }
                TextButton(onClick = { vm.closeNow() }) {
                    Text("\u2715", fontSize = 18.sp, color = Color.White)
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Color.White,
                trackColor = Color(0x33FFFFFF)
            )
        }
    }
}

@Composable
fun PlayerScreen(vm: AppViewModel, inPip: Boolean, onPip: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember { PlayerHolder.get(ctx) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val full = landscape || inPip

    val view = LocalView.current
    LaunchedEffect(landscape) {
        val w = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val c = WindowCompat.getInsetsController(w, w.decorView)
        if (landscape) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else c.show(WindowInsetsCompat.Type.systemBars())
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            if (full) Modifier.fillMaxSize()
            else Modifier.statusBarsPadding().fillMaxWidth().aspectRatio(16 / 9f)
        ) {
            AndroidView(
                factory = { c -> PlayerView(c).apply { this.player = player; useController = true } },
                update = { it.useController = !inPip },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize()
            )
            if (vm.resolving) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        if (!full) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Text(vm.now?.title ?: "กำลังโหลด…", style = MaterialTheme.typography.titleMedium)
                Text(
                    vm.now?.uploader ?: "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
                vm.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { menu = true }, enabled = vm.now != null) {
                            Text(if (vm.height > 0) "${vm.height}p" else "คุณภาพ")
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
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = onPip) { Text("PiP") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { vm.showPlayer = false }) { Text("ย่อ") }
                }
                Row(
                    Modifier.padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Switch(checked = vm.sponsorBlock, onCheckedChange = { vm.toggleSponsorBlock(it) })
                    Spacer(Modifier.width(8.dp))
                    Text("SponsorBlock (ข้ามช่วงโฆษณาในคลิป)")
                }
            }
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
