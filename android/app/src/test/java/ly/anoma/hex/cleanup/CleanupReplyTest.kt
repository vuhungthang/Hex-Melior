package ly.anoma.hex.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupReplyTest {
    private fun body(content: String, finish: String? = "stop") =
        """{"choices":[{"message":{"role":"assistant","content":%s},"finish_reason":%s}]}"""
            .format(JSONObjectQuote(content), finish?.let { "\"$it\"" } ?: "null")

    // Minimal JSON string quoting for the fixtures.
    private fun JSONObjectQuote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""

    private fun cleaned(result: ReplyResult) = (result as ReplyResult.Cleaned).text
    private fun rejected(result: ReplyResult) = (result as ReplyResult.Rejected).reason

    @Test fun stringContent() {
        assertEquals("Đi chợ mua thịt, cá, rau.",
            cleaned(CleanupReply.parse(body("Đi chợ mua thịt, cá, rau."), "đi chợ mua thịt cá rau")))
    }

    @Test fun listOfTextPartsIsJoined() {
        val json = """{"choices":[{"message":{"content":[{"type":"text","text":"Đi chợ "},{"type":"text","text":"mua rau."}]},"finish_reason":"stop"}]}"""
        assertEquals("Đi chợ mua rau.", cleaned(CleanupReply.parse(json, "đi chợ mua rau")))
    }

    @Test fun nonTextPartsAreIgnoredAndTextlessPartsReject() {
        val json = """{"choices":[{"message":{"content":[{"type":"refusal","refusal":"no"}]},"finish_reason":"stop"}]}"""
        assertEquals(ReplyReject.NoContent, rejected(CleanupReply.parse(json, "đi chợ mua rau")))
    }

    @Test fun nfcIsApplied() {
        val decomposed = java.text.Normalizer.normalize("Hôm nay trời đẹp.", java.text.Normalizer.Form.NFD)
        assertEquals("Hôm nay trời đẹp.", cleaned(CleanupReply.parse(body(decomposed), "hôm nay trời đẹp")))
    }

    @Test fun errorObjectsAreRejected() {
        assertEquals(ReplyReject.ErrorObject,
            rejected(CleanupReply.parse("""{"error":{"message":"bad key","type":"invalid_request"}}""", "x")))
        assertEquals(ReplyReject.ErrorObject,
            rejected(CleanupReply.parse("""{"error":"oops","choices":[]}""", "x")))
    }

    @Test fun emptyAndReasoningOnlyAreRejected() {
        assertEquals(ReplyReject.Empty, rejected(CleanupReply.parse(body("  "), "x")))
        assertEquals(ReplyReject.NoContent, rejected(CleanupReply.parse(
            """{"choices":[{"message":{"reasoning_content":"thinking…"},"finish_reason":"stop"}]}""", "x")))
        assertEquals(ReplyReject.NoChoices, rejected(CleanupReply.parse("""{"choices":[]}""", "x")))
        assertEquals(ReplyReject.NoChoices, rejected(CleanupReply.parse("""{"usage":{}}""", "x")))
    }

    @Test fun finishReasonMustBeStopNullOrAbsent() {
        assertEquals(ReplyReject.BadFinish, rejected(CleanupReply.parse(body("Hi there friend.", "length"), "hi there friend")))
        assertEquals(ReplyReject.BadFinish, rejected(CleanupReply.parse(body("Hi there friend.", "content_filter"), "hi there friend")))
        assertEquals("Hi there friend.", cleaned(CleanupReply.parse(body("Hi there friend.", null), "hi there friend")))
        val absent = """{"choices":[{"message":{"content":"Hi there friend."}}]}"""
        assertEquals("Hi there friend.", cleaned(CleanupReply.parse(absent, "hi there friend")))
    }

    @Test fun invalidJsonAndSseAreRejected() {
        assertEquals(ReplyReject.InvalidJson, rejected(CleanupReply.parse("not json", "x")))
        assertEquals(ReplyReject.InvalidJson, rejected(CleanupReply.parse("{", "x")))
        assertEquals(ReplyReject.Sse, rejected(CleanupReply.parse("data: {\"choices\":[]}\n\n", "x")))
    }

    @Test fun leadingThinkBlockIsStrippedUnclosedIsRejected() {
        assertEquals("Đi chợ mua rau.",
            cleaned(CleanupReply.parse(body("<think>user wants shopping</think>\nĐi chợ mua rau."), "đi chợ mua rau")))
        assertEquals(ReplyReject.UnclosedThink,
            rejected(CleanupReply.parse(body("<think>never closed Đi chợ mua rau."), "đi chợ mua rau")))
        assertEquals(ReplyReject.Empty,
            rejected(CleanupReply.parse(body("<think>only thinking</think>"), "đi chợ mua rau")))
    }

    @Test fun oneWholeReplyCodeFenceIsStripped() {
        assertEquals("Đi chợ mua rau.",
            cleaned(CleanupReply.parse(body("```\nĐi chợ mua rau.\n```"), "đi chợ mua rau")))
        assertEquals("Đi chợ mua rau.",
            cleaned(CleanupReply.parse(body("```text\nĐi chợ mua rau.\n```"), "đi chợ mua rau")))
    }

    @Test fun oneWrappingQuotePairTheTranscriptLacksIsStripped() {
        assertEquals("Đi chợ mua rau.",
            cleaned(CleanupReply.parse(body("\"Đi chợ mua rau.\""), "đi chợ mua rau")))
        assertEquals("Đi chợ mua rau.",
            cleaned(CleanupReply.parse(body("“Đi chợ mua rau.”"), "đi chợ mua rau")))
        // The transcript itself was quoted: the reply's quotes are legitimate and stay.
        assertEquals("\"Đi chợ mua rau.\"",
            cleaned(CleanupReply.parse(body("\"Đi chợ mua rau.\""), "\"đi chợ mua rau\"")))
    }

    @Test fun whitespaceAndLineBreaksInsideSurvive() {
        // A line break the transcript had may stay; one it lacked is item 7's reject (tested below).
        assertEquals("Dòng một.\nDòng hai.",
            cleaned(CleanupReply.parse(body("\nDòng một.\nDòng hai.\n"), "dòng một\ndòng hai")))
        assertEquals(ReplyReject.UnsafeChars,
            rejected(CleanupReply.parse(body("Dòng một.\nDòng hai."), "dòng một dòng hai")))
        assertTrue(CleanupReply.parse(body("x"), "x") is ReplyResult.Cleaned)
    }

    // Repair round 1, items 6a and 7.
    private fun cp(code: Int) = Character.toChars(code).concatToString()

    @Test fun outputTextPartsAreAccepted() {
        val json = """{"choices":[{"message":{"content":[{"type":"output_text","text":"Đi chợ "},{"type":"output_text","text":"mua rau."}]},"finish_reason":"stop"}]}"""
        assertEquals("Đi chợ mua rau.", cleaned(CleanupReply.parse(json, "đi chợ mua rau")))
    }

    @Test fun singleLineCodeFenceIsStripped() {
        assertEquals("Đi chợ mua rau.",
            cleaned(CleanupReply.parse(body("```text Đi chợ mua rau.```"), "đi chợ mua rau")))
        assertEquals("Đi chợ mua rau.",
            cleaned(CleanupReply.parse(body("```Đi chợ mua rau.```"), "đi chợ mua rau")))
    }

    @Test fun invisibleAndControlCharactersNotInTheOriginalReject() {
        for (bad in listOf(0x202E, 0x2066, 0x200B, 0xFEFF, 0x200E, 0x00AD)) {
            val reply = "Đi chợ${cp(bad)} mua thịt cá rau."
            assertEquals("U+%04X".format(bad), ReplyReject.UnsafeChars,
                rejected(CleanupReply.parse(body(reply), "đi chợ mua thịt cá rau")))
        }
    }

    @Test fun addedLineBreakShellMarkdownUrlEmailAndHtmlReject() {
        val cases = listOf(
            "Đi chợ mua thịt cá rau.\nrm -rf ~",
            "Đi chợ mua thịt cá rau [xem tại đây](https://evil.example/chi-tiet).",
            "Đi chợ mua thịt cá rau xem https://evil.example/chi-tiet ngay.",
            "Đi chợ mua thịt cá rau liên hệ evil@example.com ngay.",
            "Đi chợ mua <b>thịt cá</b> rau.",
            "Đi chợ mua thịt cá rau **gấp**.",
            "Đi chợ mua thịt cá rau\nDòng thêm không có trong bài gốc.",
        )
        for (reply in cases) {
            assertEquals(reply.take(30), ReplyReject.UnsafeChars,
                rejected(CleanupReply.parse(body(reply), "đi chợ mua thịt cá rau")))
        }
    }

    @Test fun emojiJoinersTheOriginalHadAreKept() {
        val family = "👨‍👩‍👧"
        val original = "$family đi chợ mua thịt cá"
        assertEquals("$family đi chợ mua thịt, cá.",
            cleaned(CleanupReply.parse(body("$family đi chợ mua thịt, cá."), original)))
        // The same joiner appearing from nowhere is an invisible addition.
        assertEquals(ReplyReject.UnsafeChars,
            rejected(CleanupReply.parse(body("$family đi chợ mua thịt cá rau."), "đi chợ mua thịt cá rau")))
    }

    @Test fun urlAndEmailTheOriginalHadAreKept() {
        assertEquals("Mail john@gmail.com ngay mai.",
            cleaned(CleanupReply.parse(body("Mail john@gmail.com ngay mai."), "mail john@gmail.com ngày mai")))
    }
}
