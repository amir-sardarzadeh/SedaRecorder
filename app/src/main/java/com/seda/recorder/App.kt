package com.seda.recorder

import android.app.Application
import android.content.Context
import com.seda.recorder.library.Library
import com.seda.recorder.library.Scores
import com.seda.recorder.library.SoundMaps
import com.seda.recorder.play.Playback
import com.seda.recorder.record.Phase
import com.seda.recorder.record.Quiet
import com.seda.recorder.record.Recorder
import com.seda.recorder.speech.Models
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class App : Application() {
    /** Work that should go on when a screen closes. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val options by lazy { OptionStore(this) }
    val library by lazy { Library(this) }
    val maps by lazy { SoundMaps(this) }
    val scores by lazy { Scores(this) }
    val models by lazy { Models(this) }

    /** The id of a recording that was rescued after the app had been stopped by force. */
    val rescued = MutableStateFlow<Long?>(null)

    /** Files that were just copied into the library, until they have been shown. */
    val imported = MutableStateFlow(emptyList<Long>())

    override fun onCreate() {
        super.onCreate()
        Recorder.init(this)
        Playback.init(this)
        scope.launch(Dispatchers.IO) {
            if (Recorder.state.value.phase == Phase.IDLE) Quiet(this@App).end()
            library.refresh()
        }
        rescue()
    }

    /** Saves recordings that were cut off, if there are any. */
    fun rescue() {
        scope.launch(Dispatchers.IO) {
            val id = Recorder.recover() ?: return@launch
            library.reload()
            rescued.value = id
        }
    }
}

val Context.app get() = applicationContext as App
