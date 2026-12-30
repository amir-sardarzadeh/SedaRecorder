package com.seda.recorder

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.seda.recorder.play.Playback
import com.seda.recorder.play.PlayerService
import com.seda.recorder.record.Recorder
import com.seda.recorder.record.ScreenTile
import com.seda.recorder.ui.AboutScreen
import com.seda.recorder.ui.CallScreen
import com.seda.recorder.ui.EqEditor
import com.seda.recorder.ui.KeepRunningScreen
import com.seda.recorder.ui.LibraryScreen
import com.seda.recorder.ui.Page
import com.seda.recorder.ui.PlayerScreen
import com.seda.recorder.ui.RecordScreen
import com.seda.recorder.ui.ScreenScreen
import com.seda.recorder.ui.SedaTheme
import com.seda.recorder.ui.SettingsScreen
import com.seda.recorder.ui.SheetScreen
import com.seda.recorder.ui.SpeechScreen
import com.seda.recorder.ui.TrashScreen
import com.seda.recorder.ui.TunerScreen
import com.seda.recorder.ui.WatchScreen
import com.seda.recorder.ui.importAll

class MainActivity : ComponentActivity() {
    private var recordNow by mutableStateOf(false)
    private var showScreen by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Android's own buttons lie directly on the page instead of on a strip of their own.
        window.isNavigationBarContrastEnforced = false
        if (savedInstanceState == null) handle(intent)
        setContent {
            SedaTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Screens(recordNow, { recordNow = false }, showScreen, { showScreen = false }) } }
        }
    }

    override fun onStart() {
        super.onStart()
        app.rescue()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        when (intent.action) {
            RECORD -> recordNow = true
            // The same way as after an import: the library shows it as soon as it knows it.
            OPEN -> app.imported.value = listOf(intent.getLongExtra(ID, 0))
            TileService.ACTION_QS_TILE_PREFERENCES -> {
                val tile = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
                showScreen = tile?.className == ScreenTile::class.java.name
            }
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { importAll(this, listOf(it)) }
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { importAll(this, it) }
        }
    }

    companion object {
        private const val RECORD = "com.seda.recorder.RECORD"
        private const val OPEN = "com.seda.recorder.OPEN"
        private const val ID = "id"

        fun recordIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).setAction(RECORD).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Opens a recording in the player. */
        fun openIntent(context: Context, id: Long): Intent =
            Intent(context, MainActivity::class.java).setAction(OPEN).putExtra(ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

private enum class Home(val label: Int, val icon: Int) {
    RECORD(R.string.record, R.drawable.ic_mic), SCREEN(R.string.screen, R.drawable.ic_screen), LIBRARY(R.string.recordings, R.drawable.ic_list), TUNER(R.string.tuner, R.drawable.ic_fork)
}

private const val EQ = "eq"
private const val PLAYER_EQ = "player-eq"
private const val SETTINGS = "settings"
private const val SPEECH = "speech"
private const val HELP = "help"
private const val ABOUT = "about"
private const val TRASH = "trash"
private const val CALLS = "calls"
private const val PLAYER = "player/"
private const val WATCH = "watch/"
private const val SHEET = "sheet/"

@Composable
private fun Screens(recordNow: Boolean, onRecording: () -> Unit, showScreen: Boolean, onScreen: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    var home by rememberSaveable { mutableStateOf(Home.RECORD) }
    // Screens on top of the three main ones, the last one visible.
    var stack by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val holder = rememberSaveableStateHolder()
    fun open(screen: String) { stack = stack + screen }
    fun back() {
        val top = stack.lastOrNull()
        if (top?.startsWith(PLAYER) == true) {
            Playback.pause()
            holder.removeState(top)
        }
        stack = stack.dropLast(1)
    }
    fun play(id: Long) { stack = stack.filter { !it.startsWith(PLAYER) } + "$PLAYER$id" }

    // While this is connected, Android shows what is playing in the notification area.
    LifecycleStartEffect(Unit) {
        val controller = MediaController.Builder(context, SessionToken(context, android.content.ComponentName(context, PlayerService::class.java))).buildAsync()
        onStopOrDispose { MediaController.releaseFuture(controller) }
    }
    LaunchedEffect(recordNow) {
        if (recordNow) {
            stack = emptyList()
            home = Home.RECORD
        }
    }
    LaunchedEffect(showScreen) {
        if (showScreen) {
            stack = emptyList()
            home = Home.SCREEN
            onScreen()
        }
    }
    val rescued by app.rescued.collectAsStateWithLifecycle()
    LaunchedEffect(rescued) {
        if (rescued != null) {
            Toast.makeText(context, R.string.rescued, Toast.LENGTH_LONG).show()
            app.rescued.value = null
        }
    }
    val imported by app.imported.collectAsStateWithLifecycle()
    LaunchedEffect(imported) {
        if (imported.isNotEmpty()) {
            home = Home.LIBRARY
            stack = emptyList()
            imported.singleOrNull()?.let(::play)
            app.imported.value = emptyList()
        }
    }
    BackHandler(stack.isNotEmpty()) { back() }

    AnimatedContent(
        stack.size to stack.lastOrNull(), contentKey = { it.second },
        transitionSpec = {
            val watching = listOf(initialState, targetState).any { it.second?.startsWith(WATCH) == true }
            // Both pages would want to show the video, so that change has no in-between.
            if (watching) EnterTransition.None togetherWith ExitTransition.None else {
                val side = if (targetState.first >= initialState.first) SlideDirection.Start else SlideDirection.End
                (fadeIn(tween(220, 40)) + slideIntoContainer(side, tween(300)) { it / 8 }) togetherWith (fadeOut(tween(120)) + slideOutOfContainer(side, tween(300)) { it / 12 })
            }
        },
        label = "page",
    ) { (_, top) -> when (top) {
        null -> MainPage(home, { home = it }) { modifier ->
            AnimatedContent(home, modifier, { fadeIn(tween(180, 50)) togetherWith fadeOut(tween(90)) }, label = "tab") { tab -> holder.SaveableStateProvider(tab) {
                when (tab) {
                    Home.RECORD -> RecordScreen(recordNow, onRecording, { open(EQ) }, { open(SETTINGS) }, { open(CALLS) }, { Recorder.dismissSaved(); play(it) })
                    Home.SCREEN -> ScreenScreen({ open(EQ) }, { open(SETTINGS) }, { open(SPEECH) }, { Recorder.dismissSaved(); play(it) })
                    Home.LIBRARY -> LibraryScreen(::play, { open(TRASH) })
                    Home.TUNER -> TunerScreen()
                }
            } }
        }
        EQ -> EqForRecording(::back)
        PLAYER_EQ -> EqForListening(::back)
        SETTINGS -> SettingsScreen(::back, { open(SPEECH) }, { open(HELP) }, { open(ABOUT) }, { open(CALLS) })
        CALLS -> CallScreen(::back)
        SPEECH -> SpeechScreen(::back)
        HELP -> KeepRunningScreen(::back)
        ABOUT -> AboutScreen(::back)
        TRASH -> TrashScreen(::back)
        else -> if (top.startsWith(WATCH)) {
            WatchScreen(top.removePrefix(WATCH).toLong(), ::back)
        } else if (top.startsWith(SHEET)) {
            SheetScreen(top.removePrefix(SHEET).toLong(), ::back)
        } else holder.SaveableStateProvider(top) {
            // Back from the sheet or the equalizer, the player shows the same tab as before.
            PlayerScreen(top.removePrefix(PLAYER).toLong(), ::back, ::play, { open(PLAYER_EQ) }, { open(SPEECH) }, { open(WATCH + top.removePrefix(PLAYER)) }, { open(SHEET + top.removePrefix(PLAYER)) })
        }
    } }
}

@Composable
private fun MainPage(home: Home, onHome: (Home) -> Unit, content: @Composable (Modifier) -> Unit) {
    val size = LocalWindowInfo.current.containerSize
    val low = with(LocalDensity.current) { size.height.toDp() } < 560.dp && size.width > size.height
    if (low) {
        // Lying on its side, a phone has more room next to the content than below it.
        Row(Modifier.displayCutoutPadding()) {
            NavigationRail(containerColor = MaterialTheme.colorScheme.background) {
                for (entry in Home.entries) NavigationRailItem(entry == home, { onHome(entry) }, { Icon(painterResource(entry.icon), null) }, label = { Text(stringResource(entry.label)) }, colors = railColors())
            }
            Scaffold { content(Modifier.weight(1f).padding(it)) }
        }
    } else {
        Scaffold(bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.background) {
                for (entry in Home.entries) NavigationBarItem(entry == home, { onHome(entry) }, { Icon(painterResource(entry.icon), null) }, label = { Text(stringResource(entry.label)) }, colors = barColors())
            }
        }) { content(Modifier.padding(it)) }
    }
}

@Composable
private fun barColors() = MaterialTheme.colorScheme.let {
    NavigationBarItemDefaults.colors(it.onPrimaryContainer, it.onSurface, it.primaryContainer, it.onSurfaceVariant, it.onSurfaceVariant)
}

@Composable
private fun railColors() = MaterialTheme.colorScheme.let {
    NavigationRailItemDefaults.colors(it.onPrimaryContainer, it.onSurface, it.primaryContainer, it.onSurfaceVariant, it.onSurfaceVariant)
}

@Composable
private fun EqForRecording(onBack: () -> Unit) {
    val store = LocalContext.current.app.options
    val options by store.options.collectAsStateWithLifecycle()
    val count = Recorder.live.count.collectAsStateWithLifecycle()
    LifecycleStartEffect(Unit) {
        Recorder.watch(true)
        onStopOrDispose { Recorder.watch(false) }
    }
    Page(stringResource(R.string.eq_recording), onBack) { modifier ->
        EqEditor(
            options.sound.eq, options.format.sampleRate, { eq -> store.change { it.copy(sound = it.sound.copy(eq = eq)) } },
            // Reading the counter redraws the picture with every new piece of sound.
            { count.value; Recorder.live.line }, modifier,
        )
    }
}

@Composable
private fun EqForListening(onBack: () -> Unit) {
    val state by Playback.state.collectAsStateWithLifecycle()
    Page(stringResource(R.string.eq_listening), onBack) { modifier -> EqEditor(state.eq, 48000, Playback::setEq, null, modifier) }
}
