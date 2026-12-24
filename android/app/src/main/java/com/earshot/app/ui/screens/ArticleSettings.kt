package com.earshot.app.ui.screens

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.earshot.app.EarshotApp
import com.earshot.app.data.articles.CloudVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

/** Settings > Articles: which voice reads web articles shared to Earshot. */
@Composable
fun ArticleSettings(divider: @Composable () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as EarshotApp
    val scope = rememberCoroutineScope()
    var voice by remember { mutableStateOf(CloudVoice.chosen(context)) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val player = remember { SamplePlayer(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { player.stop() } }

    SectionHeader("Articles")
    ChoiceRow(
        "Article voice",
        voice?.let {
            "${it.about}. Uses Deepgram credit: about 36 cents for a 2,000-word article. The article's text is sent to Deepgram. " +
                "The phone's voice reads it instead when Deepgram can't, when you're signed out, or when it's very long (over about 8,000 words)."
        } ?: "The phone's voice is free and private. The named voices sound more natural and use Deepgram credit, about 36 cents for a 2,000-word article.",
        voice,
        listOf<CloudVoice.Voice?>(null) + CloudVoice.VOICES,
        { it?.name ?: "Phone's voice" },
    ) {
        player.stop()
        problem = null
        voice = it
        CloudVoice.choose(context, it)
    }
    val picked = voice
    if (picked != null) {
        TextButton(
            enabled = !busy,
            onClick = {
                busy = true
                problem = null
                scope.launch {
                    try {
                        val file = CloudVoice.sample(app, picked)
                        if (voice == picked) player.play(file)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        problem = e.message ?: "Couldn't play a sample"
                    } finally {
                        busy = false
                    }
                }
            },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text(if (busy) "Getting a sample…" else "Hear ${picked.name}") }
    }
    problem?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
    divider()
}

/** Plays a voice sample; a podcast that's playing pauses for it and carries on after. */
private class SamplePlayer(context: Context) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0) stop() }
        .build()
    private var player: MediaPlayer? = null

    fun play(file: File) {
        stop()
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(attributes)
            p.setDataSource(file.path)
            p.setOnCompletionListener { stop() }
            p.prepare()
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                stop()
                throw IllegalStateException("Something else is using the sound right now")
            }
            p.start()
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    fun stop() {
        val p = player ?: return
        player = null
        p.release()
        audio.abandonAudioFocusRequest(focus)
    }
}
