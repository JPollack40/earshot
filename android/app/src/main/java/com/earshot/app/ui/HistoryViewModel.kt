package com.earshot.app.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.earshot.app.EarshotApp
import com.earshot.app.data.db.HistoryEpisodeInfo
import com.earshot.app.data.db.Jump
import com.earshot.app.data.db.Listen
import com.earshot.app.data.history.HistoryListen
import com.earshot.app.data.history.JumpEntry
import com.earshot.app.data.history.EpisodeTrail
import com.earshot.app.data.history.TrailPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Row 34, "Where was I": data for the Recently played page (D2) and the player's History chip (B1).
 * The listening history is this phone's plus the car's and the web player's (pulled by sync); the
 * jump record is this phone's only.
 */
class HistoryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as EarshotApp

    /** Every stretch of listening, null until loaded. */
    val listens: StateFlow<List<HistoryListen>?> = app.db.listens().observeAll()
        .map { list -> list.map { it.toHistory() } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _episodes = MutableStateFlow<Map<String, HistoryEpisodeInfo>>(emptyMap())
    /** Length and played state by episode id, for "how far". */
    val episodes: StateFlow<Map<String, HistoryEpisodeInfo>> = _episodes.asStateFlow()

    /** The search box on the Recently played page. */
    var query by mutableStateOf("")

    init {
        refreshEpisodes()
    }

    fun refreshEpisodes() {
        viewModelScope.launch {
            _episodes.value = runCatching { app.db.listens().historyEpisodes().associateBy { it.id } }.getOrDefault(emptyMap())
        }
    }

    /** B1: this episode's recent positions, newest first, leaving out the place it is at now. */
    fun trail(episodeId: String, currentMs: () -> Long?): Flow<List<TrailPoint>> =
        combine(app.db.listens().observeForEpisode(episodeId), app.db.jumps().observeForEpisode(episodeId)) { l, j ->
            EpisodeTrail.points(l.map { it.toHistory() }, j.map { it.toEntry() }, currentMs())
        }.flowOn(Dispatchers.Default)

    private fun Listen.toHistory() = HistoryListen(
        episodeId = episodeId,
        episodeTitle = episodeTitle,
        podcastTitle = podcastTitle,
        feedUrl = feedUrl,
        startedAt = startedAt,
        endedAt = endedAt,
        listenedMs = listenedMs,
        fromMs = fromMs,
        toMs = toMs,
        device = device,
    )

    private fun Jump.toEntry() = JumpEntry(at = at, fromMs = fromMs, toMs = toMs, cause = cause)
}
