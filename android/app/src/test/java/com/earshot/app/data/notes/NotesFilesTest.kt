package com.earshot.app.data.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 38 (H6): notes folder file names and what to write. */
class NotesFilesTest {

    @Test fun plainName() {
        assertEquals("Hard Fork - The AI Week.md", NotesFiles.fileName("Hard Fork", "The AI Week"))
    }

    @Test fun unsafeCharacters() {
        assertEquals("99% Invisible - Mini-Stories- Volume 9.md", NotesFiles.fileName("99% Invisible", "Mini-Stories: Volume 9"))
        assertEquals("Radiolab - What is a Why.md", NotesFiles.fileName("Radiolab", "What is a \"Why\"?"))
        assertEquals("The Daily - AC DC live.md", NotesFiles.fileName("The Daily", "AC/DC live"))
        assertEquals("A - B C.md", NotesFiles.fileName("A", "B\tC\u0000"))
    }

    @Test fun dotsAndBlanks() {
        assertEquals("Podcast - Episode.md", NotesFiles.fileName("", "  "))
        assertEquals("hidden - trailing.md", NotesFiles.fileName("...hidden", "trailing..."))
    }

    @Test fun keepsOtherLanguagesAndEmoji() {
        assertEquals("Ça va - Épisode 🎧.md", NotesFiles.fileName("Ça va", "Épisode 🎧"))
    }

    @Test fun longNamesAreCut() {
        val name = NotesFiles.fileName("Hard Fork", "x".repeat(300))
        assertTrue(name.endsWith(".md"))
        assertTrue(name.length <= 143)
        // never ends on half an emoji
        val emoji = NotesFiles.fileName("P", "🎧".repeat(200))
        assertFalse(Character.isHighSurrogate(emoji.removeSuffix(".md").last()))
    }

    private fun note(id: String, name: String, md: String) = NotesFiles.Note(id, name, md)

    @Test fun firstRunWritesEverything() {
        val plan = NotesFiles.plan(listOf(note("e1", "A - B.md", "# B"), note("e2", "A - C.md", "# C")), emptyMap())
        assertEquals(2, plan.writes.size)
        assertTrue(plan.deletes.isEmpty())
    }

    @Test fun unchangedWritesNothing() {
        val prev = mapOf("e1" to NotesFiles.Written("A - B.md", NotesFiles.hash("# B"), "doc1"))
        val plan = NotesFiles.plan(listOf(note("e1", "A - B.md", "# B")), prev)
        assertTrue(plan.writes.isEmpty())
        assertTrue(plan.deletes.isEmpty())
        assertTrue(plan.dropped.isEmpty())
    }

    @Test fun editedNoteOverwritesSameFile() {
        val prev = mapOf("e1" to NotesFiles.Written("A - B.md", NotesFiles.hash("# B"), "doc1"))
        val plan = NotesFiles.plan(listOf(note("e1", "A - B.md", "# B\n\nnew note")), prev)
        assertEquals(listOf("doc1"), plan.writes.map { it.doc })
        assertTrue(plan.deletes.isEmpty())
    }

    @Test fun renamedEpisodeReplacesItsFile() {
        val prev = mapOf("e1" to NotesFiles.Written("A - Old.md", NotesFiles.hash("# Old"), "doc1"))
        val plan = NotesFiles.plan(listOf(note("e1", "A - New.md", "# New")), prev)
        assertEquals(listOf("doc1"), plan.deletes)
        assertEquals("A - New.md", plan.writes.single().name)
        assertEquals(null, plan.writes.single().doc)
    }

    @Test fun lastBookmarkDeletedRemovesTheFile() {
        val prev = mapOf("e1" to NotesFiles.Written("A - B.md", "h", "doc1"))
        val plan = NotesFiles.plan(emptyList(), prev)
        assertEquals(listOf("doc1"), plan.deletes)
        assertEquals(listOf("e1"), plan.dropped)
    }

    @Test fun sameNamesGetNumbers() {
        val plan = NotesFiles.plan(listOf(note("b", "Show - Trailer.md", "1"), note("a", "Show - Trailer.md", "2")), emptyMap())
        assertEquals(setOf("Show - Trailer.md", "Show - Trailer (2).md"), plan.writes.map { it.name }.toSet())
        assertEquals("Show - Trailer.md", plan.writes.first { it.episodeId == "a" }.name)
    }

    @Test fun recordRoundTripAndOtherFolder() {
        val w = mapOf("e1" to NotesFiles.Written("A - B.md", "h1", "content://x/doc1"), "e2" to NotesFiles.Written("A - C.md", "h2", null))
        val json = NotesFiles.encode("content://tree/1", w)
        assertEquals(w, NotesFiles.decode(json, "content://tree/1"))
        assertTrue(NotesFiles.decode(json, "content://tree/2").isEmpty())
        assertTrue(NotesFiles.decode("not json", "content://tree/1").isEmpty())
        assertTrue(NotesFiles.decode(null, "content://tree/1").isEmpty())
    }
}
