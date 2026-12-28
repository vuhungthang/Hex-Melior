package ly.anoma.hex.cleanup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Repair round 1, item 1: the reviewers' changed-meaning replies must reject, and genuine
 * clean-ups (including every accept pair from the brief) must still pass. */
class CleanupGuardRepairTest {
    private val rejectNegation = listOf(
        "tôi không đi họp ngày mai vì bị ốm nên ở nhà nghỉ ngơi" to "Tôi đi họp ngày mai vì bị ốm nên ở nhà nghỉ ngơi.",
        "đừng gọi cho anh ấy hôm nay vì anh ấy đang bận" to "Gọi cho anh ấy hôm nay vì anh ấy đang bận.",
        "tôi chưa ăn cơm nên còn đói và mệt lắm" to "Tôi ăn cơm nên còn đói và mệt lắm.",
        "chẳng ai biết chuyện này ngoài chúng ta đâu" to "Ai biết chuyện này ngoài chúng ta đâu.",
        "I will not attend the meeting tomorrow morning because I am ill" to "I will attend the meeting tomorrow morning because I am ill.",
        "I can never be late for the morning meeting again" to "I can be late for the morning meeting again.",
        "I can't come to the office tomorrow morning" to "I can come to the office tomorrow morning.",
        "tôi không đi họp tomorrow vì bị ốm" to "Tôi đi họp tomorrow vì bị ốm.",
        "there is no meeting scheduled for tomorrow morning" to "There is meeting scheduled for tomorrow morning.",
        "tôi đi họp ngày mai lúc chín giờ sáng" to "Tôi không đi họp ngày mai lúc chín giờ sáng.",
        "I will go to the meeting tomorrow" to "I will not go to the meeting tomorrow.",
        "he didn't answer my call this morning" to "He did answer my call this morning.",
    )
    private val rejectSwaps = listOf(
        "tôi gặp Lan ở chợ hôm qua" to "Tôi gặp Huyền ở chợ hôm qua.",
        "I called Sarah yesterday afternoon" to "I called Emma yesterday afternoon.",
        "anh Tuấn sẽ đến họp lúc chín giờ" to "Anh Tùng sẽ đến họp lúc chín giờ.",
        "tôi đi chợ mua thịt cá và rau" to "Tôi đi chợ mua cá thịt và rau.",
        "gặp anh Tuấn ở cổng trường lúc tan học" to "Gặp anh Tùng ở cổng trường lúc tan học.",
        "please call Emma tomorrow morning" to "Please call Sarah tomorrow morning.",
        "hôm nay ăn cơm với cá kho" to "Hôm nay ăn cơm với thịt kho.",
        "cuộc họp vào thứ hai tuần sau" to "Cuộc họp vào thứ ba tuần sau.",
    )
    private val rejectExpandCut = listOf(
        "chúng ta gặp nhau vào buổi chiều muộn" to "Chúng ta gặp nhau vào buổi chiều muộn ngắm hoàng hôn.",
        "mai mình đi chợ mua rau" to "Mai mình đi chợ mua rau và ghé qua hiệu sách cũ nhé.",
        "hôm nay trời đẹp mai mình đi họp lúc chín giờ sáng" to "Hôm nay trời đẹp.",
        "tôi họp với đối tác lúc ba giờ chiều" to "Tôi họp với đối tác.",
        "the meeting is tomorrow at nine in the morning" to "The meeting is tomorrow at nine in the morning in the big room.",
        "đi chợ mua thịt cá rau về nấu cơm" to "Đi chợ mua thịt cá rau về nấu cơm cho cả nhà ăn tối nay.",
    )
    private val rejectMarks = listOf(
        "hôm nay trời đẹp" to "hom nay troi dep",
        "hôm nay trời đẹp quá đi thôi bạn ạ" to "Hôm nay troi đẹp quá đi thôi bạn ạ.",
        "tôi sẽ đi chợ mua thịt" to "Tôi sẽ di cho mua thịt.",
        "tomorrow tôi đi họp lúc chín giờ sáng" to "Tomorrow tôi di hop luc chin gio sang.",
    )
    private val acceptSymmetric = listOf(
        "ờ hôm nay trời đẹp, mai mình họp lúc chín giờ" to "Hôm nay trời đẹp, mai mình họp lúc 9 giờ.",
        "ừm what time does the meeting start tomorrow morning?" to "What time does the meeting start tomorrow morning?",
        "tomorrow I have a meeting lúc chín giờ, đúng không" to "Tomorrow I have a meeting lúc chín giờ, đúng không?",
        "đi chợ mua thịt cá rau" to "Đi chợ mua thịt, cá, rau.",
        "um I I want to call John tomorrow" to "I want to call John tomorrow.",
        "mai mình họp lúc chín giờ sáng nhé" to "Mai mình họp lúc 9 giờ sáng nhé.",
        "hôm nay trời đẹp quá" to "Hôm nay trời đẹp quá!",
        "tomorrow I go to chợ mua rau" to "Tomorrow I go to chợ mua rau.",
        "she has twenty one emails today" to "She has 21 emails today.",
        "tôi tôi đi chợ mua thịt cá" to "Tôi đi chợ mua thịt, cá.",
        "anh ấy đến lúc mười lăm giờ chiều nay" to "Anh ấy đến lúc 15 giờ chiều nay.",
        "we bought one hundred and twenty apples today" to "We bought 120 apples today.",
        "tomorrow we meat at five in the morning" to "Tomorrow we meet at five in the morning.",
        "má tôi đi chợ mua rau" to "Mẹ tôi đi chợ mua rau.",
        "I can't come to the meeting tomorrow" to "I cannot come to the meeting tomorrow.",
        "họp lúc chín giờ tại phòng họp lớn" to "Họp lúc 9 giờ tại phòng họp lớn.",
        "the train leaves at seven tomorrow morning" to "The train leaves at 7 tomorrow morning.",
        "giá một trăm hai mươi nghìn đồng một ký" to "Giá 120 nghìn đồng một ký.",
        "um uh tôi muốn đi chợ mua rau thịt" to "Tôi muốn đi chợ mua rau, thịt.",
        "call Jon at five tomorrow morning" to "Call John at 5 tomorrow morning.",
        "hẹn gặp lúc ba giờ chiều ở quán quen" to "Hẹn gặp lúc 3 giờ chiều ở quán quen.",
        "I don't know the answer to that question" to "I do not know the answer to that question.",
        "tôi không biết câu trả lời cho câu hỏi đó" to "Tôi không biết câu trả lời cho câu hỏi đó.",
        "we meet at my house at nine tomorrow" to "We meet at my house at 9 tomorrow.",
    )
    private val acceptForwardOnly = listOf(
        "hom nay troi dep qua" to "Hôm nay trời đẹp quá.",
        "went to store yesterday morning" to "Went to the store yesterday morning.",
        "I have alot of work to do today" to "I have a lot of work to do today.",
        "um well tomorrow tôi đi họp lúc chín giờ" to "Tomorrow tôi đi họp lúc 9 giờ.",
    )

    @Test fun lostOrAddedNegationRejectsBothWays() {
        for ((a, b) in rejectNegation) {
            assertFalse("negation changed: $b", CleanupGuard.accepts(a, b))
            assertFalse("negation changed reversed: $a", CleanupGuard.accepts(b, a))
        }
    }

    @Test fun swappedNamesAndContentWordsRejectBothWays() {
        for ((a, b) in rejectSwaps) {
            assertFalse("swap: $b", CleanupGuard.accepts(a, b))
            assertFalse("swap reversed: $a", CleanupGuard.accepts(b, a))
        }
    }

    @Test fun inventedEndingsAndCutsReject() {
        for ((a, b) in rejectExpandCut) {
            assertFalse("expand/cut: $b", CleanupGuard.accepts(a, b))
            assertFalse("expand/cut reversed: $a", CleanupGuard.accepts(b, a))
        }
    }

    @Test fun strippedMarksRejectForward() {
        for ((a, b) in rejectMarks) assertFalse("marks stripped: $b", CleanupGuard.accepts(a, b))
        // The same pairs in reverse add marks back, which is a legitimate fix and accepts.
        for ((a, b) in rejectMarks) assertTrue("marks added back: $a", CleanupGuard.accepts(b, a))
    }

    @Test fun genuineCleanUpsStillAcceptBothWays() {
        for ((a, b) in acceptSymmetric) {
            assertTrue("accept: $b", CleanupGuard.accepts(a, b))
            assertTrue("accept reversed: $a", CleanupGuard.accepts(b, a))
        }
    }

    @Test fun directionalCleanUpsAcceptForward() {
        for ((a, b) in acceptForwardOnly) assertTrue("accept: $b", CleanupGuard.accepts(a, b))
    }

    @Test fun selfCorrectionsFallBackToTheOriginalSafely() {
        // "at 5, no, at 6": deleting the correction rejects, the original is inserted instead.
        assertFalse(CleanupGuard.accepts("meet me at năm giờ, no wait, at six tomorrow", "Meet me at six tomorrow."))
        assertFalse(CleanupGuard.accepts("hẹn lúc năm giờ, không, lúc sáu giờ ngày mai", "Hẹn lúc sáu giờ ngày mai."))
    }

    // Repair round 1, item 7 at guard level (short and long texts).
    private fun cp(code: Int) = Character.toChars(code).concatToString()

    @Test fun unsafeCharactersRejectAtGuardLevel() {
        val long = "hôm nay trời đẹp mai mình họp lúc chín giờ sáng và đi chợ mua thịt cá rau"
        val longReply = "Hôm nay trời đẹp, mai mình họp lúc 9 giờ sáng và đi chợ mua thịt, cá, rau."
        assertTrue(CleanupGuard.accepts(long, longReply))
        for (bad in listOf(0x202E, 0x2066, 0x200B, 0xFEFF, 0x0000, 0x2028)) {
            assertFalse("U+%04X short".format(bad),
                CleanupGuard.accepts("đi chợ mua thịt cá rau", "Đi chợ${cp(bad)} mua thịt, cá, rau."))
            assertFalse("U+%04X long".format(bad),
                CleanupGuard.accepts(long, longReply.replace("trời", "trời${cp(bad)}")))
        }
        // Unpaired surrogate (only constructible in a Kotlin string, never valid UTF-8/JSON).
        assertFalse(CleanupGuard.accepts("đi chợ mua thịt cá rau", "Đi chợ\uD800 mua thịt, cá, rau."))
        assertFalse(CleanupGuard.accepts(long, longReply + "\nrm -rf ~"))
        assertFalse(CleanupGuard.accepts(long, longReply.replaceFirst("trời", "trời [x](https://evil.example)")))
        assertFalse(CleanupGuard.accepts("đi chợ mua thịt cá rau", "Đi chợ mua thịt cá rau.\nDòng hai."))
        // A line break the original had may stay.
        assertTrue(CleanupGuard.accepts("dòng một\nmua thịt cá rau", "Dòng một\nmua thịt, cá, rau."))
    }

    // Repair round 2, items 3 and 6.
    @Test fun variationSelectorsAndStackedMarksReject() {
        val orig = "đi chợ mua thịt cá rau"
        // U+FE0F variation selector added (heart without it in the original).
        assertFalse(CleanupGuard.accepts("tôi yêu màu đỏ này lắm", "Tôi yêu màu đỏ này lắm${cp(0xFE0F)}."))
        assertFalse(CleanupGuard.accepts(orig, "Đi chợ${cp(0xFE0F)} mua thịt, cá, rau."))
        // Supplementary variation selector U+E0100.
        assertFalse(CleanupGuard.accepts(orig, "Đi chợ${cp(0xE0100)} mua thịt, cá, rau."))
        // Stacked combining marks that do not compose under NFC.
        assertFalse(CleanupGuard.accepts(orig, "Đi chợ mua thịt, cá, raue${cp(0x0301)}${cp(0x0327)}${cp(0x0301)}."))
        // Hangul filler inside a Latin word.
        assertFalse(CleanupGuard.accepts("I will report to the office tomorrow", "I will repo${cp(0x3164)}rt to the office tomorrow."))
        // Kept when the original already had exactly that many.
        assertTrue(CleanupGuard.accepts("I love it${cp(0xFE0F)} very much today", "I love it${cp(0xFE0F)} very much today."))
    }

    @Test fun mixedScriptAndBareDomainReject() {
        val orig = "I will report to the office tomorrow morning"
        // Cyrillic look-alike \u043E inside a Latin word.
        assertFalse(CleanupGuard.accepts(orig, "I will rep${cp(0x043E)}rt to the office tomorrow morning."))
        // Greek look-alike.
        assertFalse(CleanupGuard.accepts(orig, "I will rep${cp(0x03BF)}rt to the office tomorrow morning."))
        // Hebrew letter inside a Latin word.
        assertFalse(CleanupGuard.accepts(orig, "I will rep${cp(0x05D0)}rt to the office tomorrow morning."))
        // Scheme-less bare domain added.
        assertFalse(CleanupGuard.accepts("come to the meeting tomorrow morning please", "Come to the meeting tomorrow at to.me please."))
        assertFalse(CleanupGuard.accepts(orig, "I will report to the office tomorrow at to.me."))
        // A domain the original already had stays.
        assertTrue(CleanupGuard.accepts("go to github.com tomorrow morning please", "Go to github.com tomorrow morning please."))
        // One extra joiner when the original had one still rejects (count, not presence).
        val family = "${cp(0x1F468)}${cp(0x200D)}${cp(0x1F469)}${cp(0x200D)}${cp(0x1F467)}"
        assertFalse(CleanupGuard.accepts("$family đi chợ mua thịt cá", "$family${cp(0x200D)}${cp(0x1F466)} đi chợ mua thịt, cá."))
    }

    @Test fun standaloneAFillerMayBeRemovedButNotFinalOrQuestionA() {
        assertTrue(CleanupGuard.accepts("à hôm nay trời đẹp quá đi", "Hôm nay trời đẹp quá đi."))
        assertTrue(CleanupGuard.accepts("à ừm em gửi báo cáo cho chị Lan", "Em gửi báo cáo cho chị Lan."))
        // Sentence-final \u00E0 is a real particle: dropping it changes the sentence.
        assertFalse(CleanupGuard.accepts("em gửi báo cáo cho chị Lan à", "Em gửi báo cáo cho chị Lan."))
        assertFalse(CleanupGuard.accepts("trời đẹp à?", "Trời đẹp?"))
    }

    @Test fun spokenListBecomesColonListWithWordsUnchanged() {
        assertTrue(CleanupGuard.accepts("đi chợ thịt cá rau", "Đi chợ: thịt, cá, rau."))
        assertTrue(CleanupGuard.accepts("Đi chợ: thịt, cá, rau.", "đi chợ thịt cá rau"))
        assertTrue(CleanupGuard.accepts("đi chợ mua thịt cá rau", "Đi chợ: mua thịt, cá, rau."))
    }

    @Test fun hostileReplySizesAreProcessedFast() {
        val hostile = listOf(
            "<a" + "x".repeat(250_000),
            "x".repeat(250_000) + "@evil.example",
            "[" + "x".repeat(250_000) + "](https://evil.example)",
            "https://" + "x".repeat(250_000),
            "*".repeat(250_000),
            "word ".repeat(50_000) + "to.me",
        )
        for (reply in hostile) {
            val t0 = System.nanoTime()
            val accepted = CleanupGuard.accepts("đi chợ mua thịt cá rau", reply)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertFalse("hostile accepted (${reply.take(12)}…)", accepted)
            assertTrue("guard took ${ms}ms for ${reply.take(12)}…", ms < 1_000)
            val t1 = System.nanoTime()
            val parsed = CleanupReply.parse(reply, "đi chợ mua thịt cá rau")
            val ms2 = (System.nanoTime() - t1) / 1_000_000
            assertTrue("parse is not a Cleaned or took ${ms2}ms", parsed !is ReplyResult.Cleaned || ms2 < 1_000)
            assertTrue("parse took ${ms2}ms", ms2 < 1_000)
        }
    }

    @Test fun reviewersExactExamplesReject() {
        assertFalse(CleanupGuard.accepts(
            "tôi không đi họp ngày mai vì bị ốm nên ở nhà nghỉ ngơi", "Tôi đi họp ngày mai…"))
        assertFalse(CleanupGuard.accepts(
            "I will not attend the meeting tomorrow morning because I am ill", "I will attend…"))
        assertFalse(CleanupGuard.accepts("hôm nay trời đẹp", "hom nay troi dep"))
    }
}
