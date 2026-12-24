package com.earshot.app.data.sync

/** Row 30: the checks behind Change password (I3) and Delete my account (I2), the same as the web's. */
object AccountRules {
    /** Supabase's own minimum is 6; Earshot asks for 8, as the owner console does for new accounts. */
    const val MIN_PASSWORD = 8

    /** The word to type before an account is deleted (exactly, capitals included). */
    const val DELETE_WORD = "DELETE"

    /** What's wrong with a new password, or null when it can be saved. */
    fun passwordProblem(current: String, next: String, again: String): String? = when {
        current.isEmpty() -> "Type your current password."
        next.length < MIN_PASSWORD -> "The new password needs at least $MIN_PASSWORD characters."
        next != again -> "The two new passwords don't match."
        next == current -> "The new password is the same as the current one."
        else -> null
    }

    fun deleteConfirmed(typed: String) = typed == DELETE_WORD
}
