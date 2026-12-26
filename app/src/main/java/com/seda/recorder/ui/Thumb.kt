package com.seda.recorder.ui

import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.library.Recording
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SHAPE = RoundedCornerShape(16.dp)
private const val BARS = 11

/** What a recording looks like in the list: its own sound as a small picture, or the first picture of the video. */
@Composable
fun Thumb(recording: Recording, chosen: Boolean) {
    val colors = LocalSoundColors.current
    val base = Modifier.size(56.dp).clip(SHAPE)
    // A white video would have no edge on a white card.
    val edge = if (recording.video) MaterialTheme.colorScheme.outlineVariant else colors.edge
    if (chosen) {
        Box(base.background(MaterialTheme.colorScheme.primary), Alignment.Center) { Icon(painterResource(R.drawable.ic_check), null, tint = MaterialTheme.colorScheme.onPrimary) }
        return
    }
    Box(base.background(colors.box).border(1.dp, edge, SHAPE), Alignment.Center) {
        if (recording.video) VideoStill(recording) else SoundOutline(recording)
    }
}

@Composable
private fun VideoStill(recording: Recording) {
    val context = LocalContext.current
    val still by produceState<ImageBitmap?>(null, recording.id) {
        value = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.loadThumbnail(recording.uri, Size(192, 192), null).asImageBitmap()
            } catch (e: IOException) {
                null // Some videos have no picture that can be read. The icon says enough.
            }
        }
    }
    still?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    Box(Modifier.size(26.dp).clip(CircleShape).background(Color(0x99000000)), Alignment.Center) {
        Icon(painterResource(if (still == null) R.drawable.ic_screen else R.drawable.ic_play), null, Modifier.size(14.dp), Color.White)
    }
}

@Composable
private fun SoundOutline(recording: Recording) {
    val maps = LocalContext.current.app.maps
    val colors = LocalSoundColors.current
    val color = if (recording.details.call) colors.right else colors.left
    val outline by produceState(maps.known(recording.id), recording.id) { if (value == null) value = withContext(Dispatchers.IO) { maps.outline(recording.id, BARS) } }
    val bars = outline
    if (bars == null) {
        Icon(painterResource(if (recording.details.call) R.drawable.ic_call else R.drawable.ic_wave), null, tint = color)
        return
    }
    Canvas(Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 11.dp)) {
        val step = size.width / bars.size
        for ((i, level) in bars.withIndex()) {
            val x = (i + 0.5f) * step
            val reach = level * (size.height - step * 0.55f) / 2
            drawLine(color, Offset(x, center.y - reach), Offset(x, center.y + reach + 0.1f), step * 0.55f, StrokeCap.Round)
        }
    }
}
