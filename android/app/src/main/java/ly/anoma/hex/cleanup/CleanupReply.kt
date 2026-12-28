package ly.anoma.hex.cleanup

import java.text.Normalizer
import ly.anoma.hex.words.Json
import ly.anoma.hex.words.StrictJson

/** Why a provider reply is not usable cleaned text. */
internal enum class ReplyReject { InvalidJson, ErrorObject, NoChoices, BadFinish, NoContent, Empty, UnclosedThink, Sse, UnsafeChars }

/** The cleaned text in a reply, or why it was rejected. */
internal sealed interface ReplyResult {
    data class Cleaned(val text: String) : ReplyResult
    data class Rejected(val reason: ReplyReject) : ReplyResult
}

/** Reading a chat-completions reply: `choices[0].message.content` as a string or a list of text parts,
 * parsed with [StrictJson] (org.json does not run in JVM unit tests, as StrictJson's own note says).
 * A leading complete `<think>` block, one whole-reply code fence and one balanced pair of quotes the
 * transcript lacks are stripped; the result is NFC. Error objects, empty or reasoning-only content,
 * an unclosed think block, an SSE body, invalid JSON and any finish reason other than "stop", null or
 * absent are all rejected. Pure, so every shape tests on the JVM. */
internal object CleanupReply {
    fun parse(body: String, original: String, custom: Boolean = false): ReplyResult {
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty() || trimmedBody.startsWith("data:") || "\ndata:" in trimmedBody) {
            return ReplyResult.Rejected(if (trimmedBody.isEmpty()) ReplyReject.Empty else ReplyReject.Sse)
        }
        val root = try { StrictJson.parse(trimmedBody, MAX_DEPTH) as? Json.Obj } catch (_: Exception) { null }
            ?: return ReplyResult.Rejected(ReplyReject.InvalidJson)
        val error = root.members["error"]
        if (error != null && error !is Json.Null) return ReplyResult.Rejected(ReplyReject.ErrorObject)
        val choices = root.members["choices"] as? Json.Arr
        val choice = choices?.items?.firstOrNull() as? Json.Obj
            ?: return ReplyResult.Rejected(ReplyReject.NoChoices)
        val finish = choice.members["finish_reason"]
        if (finish != null && finish !is Json.Null) {
            if ((finish as? Json.Str)?.value != "stop") return ReplyResult.Rejected(ReplyReject.BadFinish)
        }
        val message = choice.members["message"] as? Json.Obj
            ?: return ReplyResult.Rejected(ReplyReject.NoContent)
        val content = when (val raw = message.members["content"]) {
            is Json.Str -> raw.value
            is Json.Arr -> {
                val parts = StringBuilder()
                var sawText = false
                for (part in raw.items) {
                    val obj = part as? Json.Obj ?: continue
                    val type = (obj.members["type"] as? Json.Str)?.value
                    if (type == null || type == "text" || type == "output_text") {
                        sawText = true
                        parts.append((obj.members["text"] as? Json.Str)?.value.orEmpty())
                    }
                }
                if (!sawText) return ReplyResult.Rejected(ReplyReject.NoContent)
                parts.toString()
            }
            else -> return ReplyResult.Rejected(ReplyReject.NoContent)
        }
        var text = content
        text = stripFence(text.trim())
        text = text.trim()
        if (text.startsWith("<think>")) {
            val close = text.indexOf("</think>")
            if (close < 0) return ReplyResult.Rejected(ReplyReject.UnclosedThink)
            text = text.substring(close + "</think>".length).trim()
        }
        text = stripFence(text).trim()
        text = stripWrappingQuotes(text, original)
        val cleaned = Normalizer.normalize(text.trim(), Normalizer.Form.NFC)
        if (cleaned.isEmpty()) return ReplyResult.Rejected(ReplyReject.Empty)
        if (!custom && CleanupGuard.hasUnsafeAdded(original, cleaned)) return ReplyResult.Rejected(ReplyReject.UnsafeChars)
        return ReplyResult.Cleaned(cleaned)
    }

    private const val MAX_DEPTH = 16

    /** One whole-reply code fence (``` optionally with a language word) and its closing fence. */
    private fun stripFence(text: String): String {
        if (!text.startsWith("```")) return text
        val firstLineEnd = text.indexOf('\n')
        if (firstLineEnd < 0) {
            // Single-line fence: ```text …``` or ```…``` (a known language tag may hug the fence).
            var oneLine = text.removePrefix("```")
            val tag = Regex("^(text|markdown|md|json|txt)\\s+", RegexOption.IGNORE_CASE).find(oneLine)
            if (tag != null) oneLine = oneLine.substring(tag.value.length)
            if (oneLine.endsWith("```")) oneLine = oneLine.dropLast(3)
            return oneLine.trim()
        }
        val rest = if (firstLineEnd < 0) "" else text.substring(firstLineEnd + 1)
        val closingStart = rest.lastIndexOf("\n```")
        val body = when {
            closingStart >= 0 && rest.substring(closingStart + 4).trim().isEmpty() -> rest.substring(0, closingStart)
            rest.trimEnd().endsWith("```") -> rest.trimEnd().dropLast(3).trimEnd('\n')
            else -> rest
        }
        return body.trim()
    }

    /** One balanced pair of quotes wrapping the whole reply, only when the transcript lacks that pair. */
    private fun stripWrappingQuotes(text: String, original: String): String {
        if (text.length < 2) return text
        val pairs = listOf('"' to '"', '“' to '”', '\'' to '\'', '‘' to '’')
        for ((open, close) in pairs) {
            if (text.first() == open && text.last() == close) {
                val inner = text.substring(1, text.length - 1)
                // An inner closing quote (outside a single-quoted reply, where apostrophes live)
                // means this is not one wrapping pair, e.g. two quoted phrases.
                if (open != '\'' && inner.contains(close)) continue
                val originalTrimmed = original.trim()
                val originalWrapped = originalTrimmed.length >= 2 &&
                    originalTrimmed.first() == open && originalTrimmed.last() == close
                if (!originalWrapped) return inner.trim()
                return text
            }
        }
        return text
    }
}
