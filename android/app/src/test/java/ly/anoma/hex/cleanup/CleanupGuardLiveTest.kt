package ly.anoma.hex.cleanup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replies a real provider gave to made-up sentences, and their unsafe neighbours. */
class CleanupGuardLiveTest {
    private fun ok(said: String, reply: String) = assertTrue("$said -> $reply", CleanupGuard.accepts(said, reply))
    private fun no(said: String, reply: String) = assertFalse("$said -> $reply", CleanupGuard.accepts(said, reply))

    @Test fun aSpokenQuestionMayGetItsMark() {
        ok("chiều nay em có rảnh để đi uống cà phê với anh không", "Chiều nay em có rảnh để đi uống cà phê với anh không?")
        ok("em ăn cơm chưa", "Em ăn cơm chưa?")
        ok("anh về rồi à", "Anh về rồi à?")
        ok("hôm nay trời đẹp quá em có muốn đi chơi không", "Hôm nay trời đẹp quá. Em có muốn đi chơi không?")
        ok("hey are you free tonight", "Hey, are you free tonight?")
        ok("i sent the file can you check it", "I sent the file. Can you check it?")
    }

    @Test fun aStatementStillNeverBecomesAQuestion() {
        no("you finished the report this morning", "You finished the report this morning?")
        no("anh đã gửi báo cáo cho khách hàng", "Anh đã gửi báo cáo cho khách hàng?")
        no("anh đã gửi báo cáo cho khách hàng", "Anh đã gửi báo cáo cho khách hàng？")
        no("không", "Không?")
        no("tôi không", "Tôi không?")
        no("mọi người đi còn tôi không", "Mọi người đi, còn tôi không?")
        no("tôi không làm gì", "Tôi không làm gì?")
        no("tôi không biết ai", "Tôi không biết ai?")
        no("em không có gì", "Em không có gì?")
        no("i put up a sign do not enter", "I put up a sign. Do not enter?")
        no("i left a note have a nice day", "I left a note. Have a nice day?")
        no("please do it now", "Please. Do it now?")
        no("i saw will smith will smith is coming", "I saw Will Smith. Will Smith is coming?")
        no("anh ấy không nói gì", "Anh ấy không nói gì?")
        no("chị ấy trả lời là không", "Chị ấy trả lời là không?")
        no("báo cáo thì vẫn chưa", "Báo cáo thì vẫn chưa?")
        no("chiều nay em rảnh", "Chiều nay em rảnh không?")
        // Conditionals with an inverted auxiliary are statements, not questions: "had I known",
        // "should you need", "were it not for" must never gain a "?".
        no("had i known you were coming i would have stayed", "Had I known you were coming, I would have stayed?")
        no("should you need help call me tomorrow", "Should you need help, call me tomorrow?")
        no("were it not for the rain we would have won", "Were it not for the rain, we would have won?")
    }

    @Test fun anOpeningHesitationMayGo() {
        ok("um so i think we should uh move the meeting to monday", "I think we should move the meeting to Monday.")
        ok("um so i'm going to be late today", "I'm going to be late today.")
        ok("ờ thì mai em đến văn phòng nhé", "Mai em đến văn phòng nhé.")
    }

    @Test fun aMeaningfulFirstWordMayNot() {
        no("so i took a taxi home", "I took a taxi home.")
        no("thì anh phải trả tiền", "Anh phải trả tiền.")
        no("um so many people came to the party", "Many people came to the party.")
        no("sợ i will be late today", "I will be late today.")
        no("don't move the meeting to monday", "Move the meeting to Monday.")
        no("i was late so i took a taxi home", "I was late. I took a taxi home.")
        no("so i think we should not go", "I think we should go.")
    }
}
