package com.earshot.app.data.sync

/** The words Settings > Sync shows while a long sync runs (a new phone's first one takes a few minutes). */
object SyncSteps {
    fun shows(done: Int, total: Int): String = "Getting your shows: $done of $total"

    /** After [rows] rows of [table]; null for tables too small to mention. */
    fun label(table: String, rows: Int): String? = when (table) {
        "episodes" -> "Getting your episodes: $rows so far"
        "transcripts" -> "Getting transcripts: $rows so far"
        "listens" -> "Getting listening history: $rows so far"
        "episode_ai" -> "Getting chapters, summaries and ads: $rows so far"
        else -> null
    }
}
