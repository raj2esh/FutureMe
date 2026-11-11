package app.futureme.core.text

import org.junit.Assert.*
import org.junit.Test

class MarkdownTest {
    @Test fun boldWrapAndUnwrap() {
        val w = Markdown.toggleWrap("hello world", 6, 11, "**")
        assertEquals("hello **world**", w.text); assertEquals(8, w.selStart); assertEquals(13, w.selEnd)
        val u = Markdown.toggleWrap(w.text, w.selStart, w.selEnd, "**")
        assertEquals("hello world", u.text); assertEquals(6, u.selStart); assertEquals(11, u.selEnd)
    }

    @Test fun unwrapWhenSelectionIncludesMarkers() {
        val u = Markdown.toggleWrap("a **b** c", 2, 7, "**")
        assertEquals("a b c", u.text)
    }

    @Test fun italicAtEmptySelection() {
        val w = Markdown.toggleWrap("abc", 3, 3, "_")
        assertEquals("abc__", w.text); assertEquals(4, w.selStart)
    }

    @Test fun selectionClampedAndReversed() {
        assertEquals("**ab**", Markdown.toggleWrap("ab", 99, -5, "**").text)
    }

    @Test fun bulletsToggleOnAndOff() {
        val on = Markdown.toggleBullets("a\nb\nc", 0, 5)
        assertEquals("- a\n- b\n- c", on.text)
        assertEquals("a\nb\nc", Markdown.toggleBullets(on.text, 0, on.text.length).text)
    }

    @Test fun bulletsOnlyTouchSelectedLines() {
        assertEquals("a\n- b\nc", Markdown.toggleBullets("a\nb\nc", 2, 2).text)
    }

    @Test fun mixedSelectionBulletsEverything() {
        assertEquals("- a\n- b", Markdown.toggleBullets("- a\nb", 0, 5).text)
    }

    @Test fun enterContinuesAndEndsLists() {
        val e = Markdown.continueList("- item", 6)!!
        assertEquals("- item\n- ", e.text); assertEquals(9, e.selStart)
        val end = Markdown.continueList(e.text, e.selStart)!!
        assertEquals("- item\n", end.text)
        assertNull(Markdown.continueList("plain", 5))
    }

    @Test fun parsesRunsAndBullets() {
        val b = Markdown.parse("- a **bold** and _it_ end\nplain")
        assertTrue(b[0].bullet); assertFalse(b[1].bullet)
        assertEquals(listOf("a ", "bold", " and ", "it", " end"), b[0].runs.map { it.text })
        assertTrue(b[0].runs[1].bold); assertTrue(b[0].runs[3].italic)
    }

    @Test fun snakeCaseIsNotItalic() {
        val runs = Markdown.parse("my_var_name here")[0].runs
        assertEquals(1, runs.size); assertFalse(runs[0].italic)
    }

    @Test fun unbalancedMarkersStayLiteral() {
        assertEquals("**oops", Markdown.parse("**oops")[0].runs.joinToString("") { it.text })
    }

    @Test fun spansCoverBoldAndMarkers() {
        val s = Markdown.spans("x **y** z")
        assertTrue(s.any { it.bold && it.start == 2 && it.end == 7 })
        assertEquals(2, s.count { it.marker })
    }

    @Test fun plainTextRendersBullets() {
        assertEquals("• a\nb", Markdown.plainText("- **a**\nb"))
    }

    @Test fun undoRedo() {
        val u = UndoStack<String>()
        u.reset("")
        u.push("a"); u.push("ab"); u.push("ab")
        assertEquals("a", u.undo()); assertEquals("", u.undo()); assertNull(u.undo())
        assertEquals("a", u.redo()); assertEquals("ab", u.redo()); assertNull(u.redo())
        u.undo(); u.push("x")
        assertFalse(u.canRedo)
    }

    @Test fun undoLimit() {
        val u = UndoStack<Int>(limit = 3); u.reset(0)
        for (i in 1..10) u.push(i)
        var n = 0; while (u.undo() != null) n++
        assertEquals(3, n)
    }
}
