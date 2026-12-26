package com.seda.recorder.ui

import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.library.Line
import com.seda.recorder.library.TranscriptStore
import com.seda.recorder.play.Playback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val SHADE = Color(0x99050A09)
private val DEEP = Color(0xCC050A09)

/** The pictures of the video that is loaded, with its transcript as subtitles, [lift] above the bottom. */
@Composable
private fun VideoPicture(id: Long, position: () -> Float, modifier: Modifier, lift: Dp = 0.dp) {
    val context = LocalContext.current
    val state by Playback.state.collectAsStateWithLifecycle()
    val changes by TranscriptStore.changes.collectAsStateWithLifecycle()
    val lines by produceState(emptyList<Line>(), id, changes) {
        value = withContext(Dispatchers.IO) { TranscriptStore(context).load(id) }?.lines.orEmpty()
    }
    Box(modifier.background(Color.Black), Alignment.Center) {
        AndroidView(::TextureView, Modifier.aspectRatio(state.shape ?: 1f), onRelease = Playback::hideFrom, update = Playback::showOn)
        val line = lines.lastOrNull { it.start <= position() }?.takeIf { position() < it.end + 0.5f }
        if (line != null) {
            Text(
                line.text, Modifier.align(Alignment.BottomCenter).padding(bottom = lift).padding(12.dp).background(SHADE, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
                color = Color.White, textAlign = TextAlign.Center, style = TextStyle(textDirection = TextDirection.Content),
            )
        }
    }
}

@Composable
fun VideoBox(id: Long, position: () -> Float, onFull: () -> Unit, modifier: Modifier) = Box(modifier.clip(CARD)) {
    VideoPicture(id, position, Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.full_screen), onClick = onFull))
    // A darker spot behind it, because the video may be white there.
    OnVideo(R.drawable.ic_full, stringResource(R.string.full_screen), 40.dp, Modifier.align(Alignment.TopEnd).padding(8.dp), onFull)
}

/** A round button that can be seen on any picture. */
@Composable
private fun OnVideo(icon: Int, label: String, size: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) =
    IconButton(onClick, modifier.size(size), colors = IconButtonDefaults.iconButtonColors(SHADE, Color.White)) { Icon(painterResource(icon), label, Modifier.size(size * 0.5f)) }

/** A video on the whole screen. The controls disappear after a moment. */
@Composable
fun WatchScreen(id: Long, onBack: () -> Unit) {
    val recordings by LocalContext.current.app.library.recordings.collectAsStateWithLifecycle()
    val recording = recordings?.firstOrNull { it.id == id }
    val state by Playback.state.collectAsStateWithLifecycle()
    var needle by remember { mutableFloatStateOf(Playback.seconds) }
    var controls by remember { mutableStateOf(true) }
    var touches by remember { mutableIntStateOf(0) }
    val length = maxOf(recording?.seconds ?: 0f, 0.1f)
    val window = LocalActivity.current?.window

    LaunchedEffect(state.playing) {
        while (state.playing) withFrameNanos { needle = Playback.seconds }
        needle = Playback.seconds
    }
    LaunchedEffect(controls, state.playing, touches) {
        if (controls && state.playing) {
            delay(3000)
            controls = false
        }
    }
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, null) { controls = !controls }) {
        VideoPicture(id, { needle }, Modifier.fillMaxSize(), if (controls) 112.dp else 16.dp)
        AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            NightTheme { Controls(recording?.name.orEmpty(), state.playing, needle, length, onBack) { needle = it; touches++; Playback.seek(it) } }
        }
    }
}

@Composable
private fun Controls(name: String, playing: Boolean, needle: Float, length: Float, onBack: () -> Unit, onSeek: (Float) -> Unit) = Box(Modifier.fillMaxSize()) {
    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(140.dp).background(Brush.verticalGradient(listOf(DEEP, Color.Transparent))))
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(200.dp).background(Brush.verticalGradient(listOf(Color.Transparent, DEEP))))
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            OnVideo(R.drawable.ic_back, stringResource(R.string.back), 48.dp, onClick = onBack)
            Text(name, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.align(Alignment.Center), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
            OnVideo(R.drawable.ic_replay, stringResource(R.string.jump_back, Playback.JUMP), 56.dp) { onSeek((needle - Playback.JUMP).coerceAtLeast(0f)) }
            OnVideo(if (playing) R.drawable.ic_pause else R.drawable.ic_play, stringResource(if (playing) R.string.pause else R.string.play), 80.dp, onClick = Playback::toggle)
            OnVideo(R.drawable.ic_forward, stringResource(R.string.jump_ahead, Playback.JUMP), 56.dp) { onSeek((needle + Playback.JUMP).coerceAtMost(length)) }
        }
        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Slider(needle.coerceIn(0f, length), onSeek, valueRange = 0f..length)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { for (time in listOf(needle, length)) Text(clock(time), color = Color.White, style = MaterialTheme.typography.labelLarge) }
        }
    }
}
