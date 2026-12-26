package com.seda.recorder.screen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.seda.recorder.R
import com.seda.recorder.ScreenInput
import com.seda.recorder.app
import com.seda.recorder.record.Phase
import com.seda.recorder.record.Recorder
import com.seda.recorder.record.RecorderService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Lies invisibly over whatever is on the screen while Android asks for permission, and counts down. */
class ScreenStart : ComponentActivity() {
    private var number by mutableIntStateOf(0)
    private val options get() = app.options.options.value.screen

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        // Android wants this permission for the phone's own sound as well.
        if (answers[Manifest.permission.RECORD_AUDIO] == false) Toast.makeText(this, R.string.video_without_sound, Toast.LENGTH_LONG).show()
        askForScreen()
    }
    private val screen = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val permit = result.data
        if (result.resultCode == RESULT_OK && permit != null) start(permit) else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { if (number > 0) Countdown() }
        if (savedInstanceState != null) return
        if (Recorder.state.value.phase != Phase.IDLE) {
            Toast.makeText(this, R.string.already_recording, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val wanted = buildList {
            if (options.input != ScreenInput.NONE) add(Manifest.permission.RECORD_AUDIO)
            if (options.camera) add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isEmpty()) askForScreen() else permissions.launch(wanted.toTypedArray())
    }

    private fun askForScreen() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        screen.launch(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                manager.createScreenCaptureIntent(
                    if (options.oneApp) MediaProjectionConfig.createConfigForUserChoice() else MediaProjectionConfig.createConfigForDefaultDisplay(),
                )
            } else {
                manager.createScreenCaptureIntent()
            },
        )
    }

    private fun start(permit: Intent) {
        lifecycleScope.launch {
            // When recording one app, Android has already opened it.
            if (options.countdown && !options.oneApp) for (n in 3 downTo 1) {
                number = n
                delay(1000)
            }
            number = 0
            RecorderService.startScreen(this@ScreenStart, permit)
            finish()
        }
    }

    @Composable
    private fun Countdown() = Box(Modifier.fillMaxSize().clickable { finish() }, Alignment.Center) {
        val ring = remember(number) { Animatable(1f) }
        LaunchedEffect(number) { ring.animateTo(0f, tween(1000, easing = LinearEasing)) }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(
                Modifier.size(148.dp).background(SHADE, CircleShape).border(1.dp, EDGE, CircleShape).drawBehind {
                    val line = 5.dp.toPx()
                    drawArc(RED, -90f, 360 * ring.value, false, Offset(line * 2, line * 2), Size(size.width - line * 4, size.height - line * 4), style = Stroke(line, cap = StrokeCap.Round))
                },
                Alignment.Center,
            ) { Text("$number", color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Light) }
            Text(stringResource(R.string.tap_to_cancel), Modifier.background(SHADE, CircleShape).border(1.dp, EDGE, CircleShape).padding(horizontal = 18.dp, vertical = 10.dp), color = Color.White)
        }
    }

    companion object {
        private val SHADE = Color(0xF510201D)
        private val EDGE = Color(0x40D8FFF6)
        private val RED = Color(0xFFFF7A5C)

        fun open(context: Context) = context.startActivity(Intent(context, ScreenStart::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
