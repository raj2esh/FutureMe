package app.futureme.core.text

/** Tiny markdown subset used by the editor and reader: **bold**, _italic_, and "- " / "1. " list lines. */
object Markdown {
    data class Edit(val text: String, val selStart: Int, val selEnd: Int)
    data class Span(val start: Int, val end: Int, val bold: Boolean, val italic: Boolean, val marker: Boolean)

    private val boldRe = Regex("""\*\*(?=\S)(.+?)(?<=\S)\*\*""")
    private val italicRe = Regex("""(?<![\w_])_(?=\S)(.+?)(?<=\S)_(?![\w_])""")

    /** Style spans over the raw text (marker characters flagged so the editor can dim them). */
    fun spans(text: String): List<Span> {
        val out = mutableListOf<Span>()
        boldRe.findAll(text).forEach { m ->
            out += Span(m.range.first, m.range.last + 1, bold = true, italic = false, marker = false)
            out += Span(m.range.first, m.range.first + 2, false, false, true)
            out += Span(m.range.last - 1, m.range.last + 1, false, false, true)
        }
        italicRe.findAll(text).forEach { m ->
            out += Span(m.range.first, m.range.last + 1, bold = false, italic = true, marker = false)
            out += Span(m.range.first, m.range.first + 1, false, false, true)
            out += Span(m.range.last, m.range.last + 1, false, false, true)
        }
        return out
    }

    /** Wraps the selection in [marker] ("**" or "_"), or unwraps if it is already wrapped. */
    fun toggleWrap(text: String, selStart: Int, selEnd: Int, marker: String): Edit {
        val s = minOf(selStart, selEnd).coerceIn(0, text.length)
        val e = maxOf(selStart, selEnd).coerceIn(0, text.length)
        val m = marker.length
        if (s >= m && e + m <= text.length && text.substring(s - m, s) == marker && text.substring(e, e + m) == marker) {
            return Edit(text.removeRange(e, e + m).removeRange(s - m, s), s - m, e - m)
        }
        if (e - s >= 2 * m && text.substring(s, s + m) == marker && text.substring(e - m, e) == marker) {
            return Edit(text.substring(0, s) + text.substring(s + m, e - m) + text.substring(e), s, e - 2 * m)
        }
        return Edit(text.substring(0, s) + marker + text.substring(s, e) + marker + text.substring(e), s + m, e + m)
    }

    private val bulletRe = Regex("""^(\s*)- """)

    /** Toggles "- " bullets on every line touched by the selection. If all are bullets, removes them. */
    fun toggleBullets(text: String, selStart: Int, selEnd: Int): Edit {
        val s = minOf(selStart, selEnd).coerceIn(0, text.length)
        val e = maxOf(selStart, selEnd).coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', s - 1).let { if (it < 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', e).let { if (it < 0) text.length else it }
        val block = text.substring(lineStart, lineEnd)
        val lines = block.split('\n')
        val allBullets = lines.all { bulletRe.containsMatchIn(it) }
        val changed = lines.map { if (allBullets) it.replaceFirst(bulletRe, "$1") else if (bulletRe.containsMatchIn(it)) it else "- $it" }
        val newBlock = changed.joinToString("\n")
        val delta = newBlock.length - block.length
        return Edit(text.substring(0, lineStart) + newBlock + text.substring(lineEnd), s + if (allBullets) -minOf(2, s - lineStart) else 2, e + delta)
    }

    /** Enter on a bullet line continues the list; Enter on an empty bullet ends it. Returns null if not applicable. */
    fun continueList(text: String, cursor: Int): Edit? {
        val lineStart = text.lastIndexOf('\n', cursor - 1).let { if (it < 0) 0 else it + 1 }
        val line = text.substring(lineStart, cursor)
        val m = bulletRe.find(line) ?: return null
        return if (line.trim() == "-") {
            Edit(text.removeRange(lineStart, cursor), lineStart, lineStart)
        } else {
            val ins = "\n" + m.groupValues[1] + "- "
            Edit(text.substring(0, cursor) + ins + text.substring(cursor), cursor + ins.length, cursor + ins.length)
        }
    }

    // ---- reader ----
    data class Run(val text: String, val bold: Boolean, val italic: Boolean)
    data class Block(val bullet: Boolean, val runs: List<Run>)

    fun parse(text: String): List<Block> = text.split('\n').map { line ->
        val m = bulletRe.find(line)
        val content = if (m != null) line.substring(m.range.last + 1) else line
        Block(m != null, runs(content))
    }

    private fun runs(line: String): List<Run> {
        val out = mutableListOf<Run>()
        var i = 0
        val plain = StringBuilder()
        fun flush() { if (plain.isNotEmpty()) { out += Run(plain.toString(), false, false); plain.clear() } }
        while (i < line.length) {
            val b = boldRe.matchAt(line, i)
            if (b != null) { flush(); out += Run(b.groupValues[1], true, false); i = b.range.last + 1; continue }
            val it = italicRe.matchAt(line, i)
            if (it != null) { flush(); out += Run(it.groupValues[1], false, true); i = it.range.last + 1; continue }
            plain.append(line[i]); i++
        }
        flush()
        return out
    }

    fun plainText(text: String): String = parse(text).joinToString("\n") { b ->
        (if (b.bullet) "• " else "") + b.runs.joinToString("") { it.text }
    }
}

/** Snapshot-based undo/redo. Consecutive pushes of equal values are ignored. */
class UndoStack<T>(private val limit: Int = 100) {
    private val undo = ArrayDeque<T>()
    private val redo = ArrayDeque<T>()
    private var current: T? = null

    fun reset(value: T) { undo.clear(); redo.clear(); current = value }

    fun push(value: T) {
        if (value == current) return
        current?.let { undo.addLast(it) }
        if (undo.size > limit) undo.removeFirst()
        redo.clear()
        current = value
    }

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun undo(): T? {
        val prev = undo.removeLastOrNull() ?: return null
        current?.let { redo.addLast(it) }
        current = prev
        return prev
    }

    fun redo(): T? {
        val next = redo.removeLastOrNull() ?: return null
        current?.let { undo.addLast(it) }
        current = next
        return next
    }
}
