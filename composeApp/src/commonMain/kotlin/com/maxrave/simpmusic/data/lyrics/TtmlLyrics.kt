package com.maxrave.simpmusic.data.lyrics

/**
 * Apple Music's word-timed lyric format: one `<p>` per sung line holding one
 * timed `<span>` per syllable. Syllables of one word are adjacent spans with
 * no whitespace between them, so whitespace — not span boundaries — is what
 * separates words.
 *
 * Read with a small purpose-built XML tokenizer instead of a DOM library, so
 * the parser runs identically on every KMP target. The tokenizer only needs
 * to survive well-formed provider documents: elements, attributes, text,
 * comments, processing instructions, CDATA and self-closing tags.
 */
internal object TtmlLyrics {
    /** Roles that are not this line: alternate renderings of the same words. */
    private val SKIPPED_ROLES = setOf("x-translation", "x-roman")

    /** The answering vocal, collected apart and carried as [LyricLine.background]. */
    private const val BACKGROUND_ROLE = "x-bg"

    fun parse(ttml: String): List<LyricLine> =
        runCatching {
            val root = MiniXml.parse(ttml) ?: return@runCatching emptyList()
            val paragraphs = root.descendants("p")
            val sung = ArrayList<Pair<LyricLine, String?>>(paragraphs.size)
            for (paragraph in paragraphs) {
                val line = lineFrom(paragraph) ?: continue
                sung += line to paragraph.attr("ttm:agent")?.takeIf { it.isNotEmpty() }
            }
            sung.sortBy { it.first.timeMs }

            val sides = lineAlignments(sung.map { it.second }, agentTypes(root))
            sung
                .mapIndexed { index, (line, _) -> line.copy(alignment = sides[index]) }
                .withInstrumentalGaps()
        }.getOrDefault(emptyList())

    /** The `<ttm:agent>` declarations in the head, as id to declared type. */
    private fun agentTypes(root: MiniXml.Element): Map<String, String> {
        var agents = root.descendants("ttm:agent")
        if (agents.isEmpty()) agents = root.descendants("agent")
        val types = HashMap<String, String>(agents.size)
        for (agent in agents) {
            val id = agent.attr("xml:id")?.takeIf { it.isNotEmpty() } ?: continue
            val type = agent.attrs["type"]?.takeIf { it.isNotEmpty() } ?: continue
            types[id] = type
        }
        return types
    }

    private fun lineFrom(paragraph: MiniXml.Element): LyricLine? {
        val pieces = mutableListOf<Piece>()
        val backingPieces = mutableListOf<Piece>()
        collect(paragraph, pieces, backingPieces)
        val words = mergeIntoWords(pieces)
        val backing =
            mergeIntoWords(backingPieces).takeIf { it.isNotEmpty() }?.let { backingWords ->
                LyricLine(
                    timeMs = backingWords.first().startMs,
                    text = backingWords.joinToString(" ") { word -> word.text },
                    words = backingWords,
                )
            }

        if (words.isEmpty()) {
            // Line-synced TTML: a <p> with a stamp and bare text, no spans.
            val text = paragraph.textContent().trim()
            val begin = time(paragraph.attrs["begin"]) ?: return null
            if (text.isEmpty()) return null
            val end = time(paragraph.attrs["end"])?.takeIf { it > begin }
            return LyricLine(timeMs = begin, text = text, sungUntilMs = end)
        }

        val begin = time(paragraph.attrs["begin"]) ?: words.first().startMs
        return LyricLine(
            timeMs = minOf(begin, words.first().startMs),
            text = words.joinToString(" ") { it.text },
            words = words,
            background = backing,
        )
    }

    /**
     * Flattens a paragraph into timed spans and the whitespace between them.
     * Nested spans recurse to their timed leaves, so only innermost timings
     * survive. Spans marked [BACKGROUND_ROLE] — and everything under them —
     * go to the backing sink instead.
     */
    private fun collect(
        node: MiniXml.Element,
        out: MutableList<Piece>,
        backing: MutableList<Piece>,
    ) {
        for (child in node.children) {
            when (child) {
                is MiniXml.Element -> {
                    val role = child.attr("ttm:role")
                    if (role in SKIPPED_ROLES) continue
                    val sink = if (role == BACKGROUND_ROLE) backing else out
                    val begin = time(child.attrs["begin"])
                    val end = time(child.attrs["end"])
                    if (begin != null && end != null && !hasTimedChild(child)) {
                        sink += Piece.Timed(child.textContent(), begin, end)
                    } else {
                        collect(child, sink, backing)
                    }
                }
                is MiniXml.TextNode -> {
                    if (child.text.isNotEmpty()) out += Piece.Text(child.text)
                }
            }
        }
    }

    private fun hasTimedChild(element: MiniXml.Element): Boolean =
        element.children.filterIsInstance<MiniXml.Element>().any { child ->
            child.attrs["begin"].let { !it.isNullOrEmpty() } || hasTimedChild(child)
        }

    /**
     * Glues syllables back into words. A word ends at the first whitespace
     * after it; untimed text before any span has no timing to join and is
     * dropped, trailing punctuation after a span belongs to its word.
     */
    private fun mergeIntoWords(pieces: List<Piece>): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        val current = StringBuilder()
        val syllables = mutableListOf<LyricSyllable>()
        var start = 0L
        var end = 0L
        var timed = false

        fun flush() {
            val text = current.toString().trim()
            current.setLength(0)
            if (text.isNotEmpty() && timed) {
                words += LyricWord(start, end, text, LyricSyllable.normalized(syllables, text.length))
            }
            syllables.clear()
            timed = false
        }

        pieces.forEach { piece ->
            when (piece) {
                is Piece.Text -> {
                    when {
                        piece.text.isBlank() -> flush()
                        timed -> current.append(piece.text)
                        else -> Unit
                    }
                }
                is Piece.Timed -> {
                    if (piece.text.isBlank()) return@forEach
                    if (piece.text.first().isWhitespace()) flush()
                    if (current.isEmpty()) start = piece.start
                    val from = current.length
                    current.append(piece.text.trim())
                    syllables += LyricSyllable(piece.start, piece.end, from, current.length)
                    end = piece.end
                    timed = true
                    if (piece.text.last().isWhitespace()) flush()
                }
            }
        }
        flush()
        return words
    }

    /**
     * TTML clock values in milliseconds: `27.395`, `1:05.20`, `1:02:03.4`, or
     * a plain number with an `s`/`ms` unit.
     */
    fun time(value: String?): Long? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.endsWith("ms")) return raw.dropLast(2).toDoubleOrNull()?.toLong()
        val stripped = raw.removeSuffix("s")
        val seconds =
            when (val parts = stripped.split(':')) {
                else -> {
                    when (parts.size) {
                        1 -> {
                            parts[0].toDoubleOrNull()
                        }
                        2 -> {
                            parts[0].toDoubleOrNull()?.let { m -> parts[1].toDoubleOrNull()?.let { m * 60 + it } }
                        }
                        3 -> {
                            parts[0].toDoubleOrNull()?.let { h ->
                                parts[1].toDoubleOrNull()?.let { m ->
                                    parts[2].toDoubleOrNull()?.let { h * 3600 + m * 60 + it }
                                }
                            }
                        }
                        else -> {
                            null
                        }
                    }
                }
            } ?: return null
        return (seconds * 1000).toLong()
    }

    private sealed interface Piece {
        data class Text(
            val text: String,
        ) : Piece

        data class Timed(
            val text: String,
            val start: Long,
            val end: Long,
        ) : Piece
    }
}

/** A minimal XML tree: just enough structure to read lyric documents. */
internal sealed interface MiniXml {
    data class Element(
        val tag: String,
        val attrs: Map<String, String>,
        val children: List<MiniXml>,
    ) : MiniXml {
        /** Attribute by qualified name (`ttm:agent`), falling back to its local part (`agent`). */
        fun attr(qualifiedName: String): String? = attrs[qualifiedName] ?: attrs[qualifiedName.substringAfter(':')]

        fun textContent(): String = buildString { appendText(this) }

        private fun appendText(out: StringBuilder) {
            for (child in children) {
                when (child) {
                    is Element -> child.appendText(out)
                    is TextNode -> out.append(child.text)
                }
            }
        }

        /** All descendant elements with [tag], in document order. */
        fun descendants(tag: String): List<Element> {
            val out = ArrayList<Element>()

            fun walk(node: MiniXml) {
                if (node is Element) {
                    if (node.tag == tag) out += node
                    node.children.forEach(::walk)
                }
            }
            children.forEach(::walk)
            return out
        }
    }

    data class TextNode(
        val text: String,
    ) : MiniXml

    companion object {
        /**
         * Parses [xml] into a tree under a synthetic `#root` element, or null
         * when the document is too malformed to read at all.
         */
        fun parse(xml: String): Element? {
            val root = Builder("#root", emptyMap())
            val stack = ArrayDeque<Builder>()
            stack.addLast(root)
            var index = 0
            val length = xml.length

            fun currentText(
                from: Int,
                to: Int,
            ) {
                if (to > from) {
                    stack.last().children += TextNode(EnhancedLrc.decodeEntities(xml.substring(from, to)))
                }
            }

            while (index < length) {
                val open = xml.indexOf('<', index)
                if (open < 0) {
                    currentText(index, length)
                    break
                }
                currentText(index, open)
                when {
                    xml.startsWith("<!--", open) -> {
                        val close = xml.indexOf("-->", open + 4)
                        if (close < 0) return null
                        index = close + 3
                    }
                    xml.startsWith("<![CDATA[", open) -> {
                        val close = xml.indexOf("]]>", open + 9)
                        if (close < 0) return null
                        stack.last().children += TextNode(xml.substring(open + 9, close))
                        index = close + 3
                    }
                    xml.startsWith("<?", open) -> {
                        val close = xml.indexOf("?>", open + 2)
                        if (close < 0) return null
                        index = close + 2
                    }
                    xml.startsWith("<!", open) -> {
                        val close = xml.indexOf('>', open + 2)
                        if (close < 0) return null
                        index = close + 1
                    }
                    xml.startsWith("</", open) -> {
                        val close = xml.indexOf('>', open + 2)
                        if (close < 0 || stack.size <= 1) return null
                        stack.removeLast()
                        index = close + 1
                    }
                    else -> {
                        var cursor = open + 1
                        val nameStart = cursor
                        while (cursor < length && !xml[cursor].isWhitespace() && xml[cursor] != '>' && xml[cursor] != '/') cursor++
                        val tag = xml.substring(nameStart, cursor)
                        if (tag.isEmpty()) return null
                        val attrs = LinkedHashMap<String, String>()
                        var selfClosing = false
                        var tagDone = false
                        while (cursor < length && !tagDone) {
                            while (cursor < length && xml[cursor].isWhitespace()) cursor++
                            if (cursor >= length) return null
                            when (xml[cursor]) {
                                '>' -> {
                                    cursor++
                                    tagDone = true
                                }
                                '/' -> {
                                    if (cursor + 1 < length && xml[cursor + 1] == '>') {
                                        selfClosing = true
                                        cursor += 2
                                        tagDone = true
                                    } else {
                                        return null
                                    }
                                }
                                else -> {
                                    val attrStart = cursor
                                    while (cursor < length && xml[cursor] != '=' && !xml[cursor].isWhitespace() &&
                                        xml[cursor] != '>' && xml[cursor] != '/'
                                    ) {
                                        cursor++
                                    }
                                    val attrName = xml.substring(attrStart, cursor)
                                    while (cursor < length && xml[cursor].isWhitespace()) cursor++
                                    var attrValue = ""
                                    if (cursor < length && xml[cursor] == '=') {
                                        cursor++
                                        while (cursor < length && xml[cursor].isWhitespace()) cursor++
                                        if (cursor < length && (xml[cursor] == '"' || xml[cursor] == '\'')) {
                                            val quote = xml[cursor]
                                            val valueStart = ++cursor
                                            val valueEnd = xml.indexOf(quote, valueStart)
                                            if (valueEnd < 0) return null
                                            attrValue = xml.substring(valueStart, valueEnd)
                                            cursor = valueEnd + 1
                                        }
                                    }
                                    if (attrName.isNotEmpty()) {
                                        attrs[attrName] = EnhancedLrc.decodeEntities(attrValue)
                                    }
                                }
                            }
                        }
                        if (!tagDone) return null
                        val element = Builder(tag, attrs)
                        stack.last().children += element
                        if (!selfClosing) stack.addLast(element)
                        index = cursor
                    }
                }
            }
            if (stack.size != 1) return null

            fun freeze(builder: Builder): Element =
                Element(
                    builder.tag,
                    builder.attrs,
                    builder.children.map { child ->
                        if (child is Builder) freeze(child) else child as MiniXml
                    },
                )
            return freeze(root)
        }
    }

    /** Mutable element under construction while its children are still arriving. */
    private class Builder(
        val tag: String,
        val attrs: Map<String, String>,
    ) {
        val children = ArrayList<Any>()
    }
}