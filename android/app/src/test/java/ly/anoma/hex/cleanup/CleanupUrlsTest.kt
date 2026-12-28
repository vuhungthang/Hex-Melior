package ly.anoma.hex.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupUrlsTest {
    @Test fun endpointAppendsChatCompletionsToTheBaseAsEntered() {
        assertEquals("https://api.example.com/v1/chat/completions", CleanupUrls.endpoint("https://api.example.com/v1"))
        assertEquals("https://api.example.com/chat/completions", CleanupUrls.endpoint("https://api.example.com"))
        assertEquals("https://api.example.com:8443/v1/chat/completions",
            CleanupUrls.endpoint("https://api.example.com:8443/v1"))
    }

    @Test fun endpointTrimsTrailingSlashesAndNeverInventsV1() {
        assertEquals("https://api.example.com/chat/completions", CleanupUrls.endpoint("https://api.example.com/"))
        assertEquals("https://api.example.com/v1/chat/completions", CleanupUrls.endpoint("https://api.example.com/v1///"))
        assertEquals("https://api.example.com/chat/completions", CleanupUrls.endpoint("https://api.example.com/chat/completions/"))
        assertEquals("https://api.example.com/v1/chat/completions", CleanupUrls.endpoint("https://api.example.com/v1/chat/completions"))
    }

    @Test fun onlyHttpsWithAHostIsAccepted() {
        assertEquals(UrlProblem.NotHttps, CleanupUrls.validate("http://api.example.com/v1"))
        assertEquals(UrlProblem.NotHttps, CleanupUrls.validate("api.example.com/v1"))
        assertEquals(UrlProblem.NotHttps, CleanupUrls.validate("ftp://api.example.com"))
        assertEquals(UrlProblem.Blank, CleanupUrls.validate(""))
        assertEquals(UrlProblem.Blank, CleanupUrls.validate("  "))
        assertEquals(UrlProblem.Blank, CleanupUrls.validate(null))
        assertEquals(UrlProblem.NoHost, CleanupUrls.validate("https:///v1"))
        assertEquals(UrlProblem.Malformed, CleanupUrls.validate("https://api .example.com"))
        assertNull(CleanupUrls.validate("https://api.example.com/v1"))
        assertNull(CleanupUrls.endpoint("http://api.example.com/v1"))
    }

    @Test fun userInfoQueryAndFragmentAreRejected() {
        assertEquals(UrlProblem.UserInfo, CleanupUrls.validate("https://user@api.example.com/v1"))
        assertEquals(UrlProblem.UserInfo, CleanupUrls.validate("https://user:pass@api.example.com/v1"))
        assertEquals(UrlProblem.QueryOrFragment, CleanupUrls.validate("https://api.example.com/v1?key=1"))
        assertEquals(UrlProblem.QueryOrFragment, CleanupUrls.validate("https://api.example.com/v1#frag"))
        assertNull(CleanupUrls.endpoint("https://user@api.example.com/v1"))
    }

    @Test fun hostBindingComparesHostsCaseInsensitively() {
        assertEquals("api.example.com", CleanupUrls.hostOf("https://API.Example.com/v1"))
        assertEquals("api.example.com", CleanupUrls.hostOf("https://api.example.com:8443/v1"))
        assertNull(CleanupUrls.hostOf("http://api.example.com"))
        assertTrue(CleanupUrls.hostClearsKey("api.example.com", "other.example.com", hasKey = true))
        assertFalse(CleanupUrls.hostClearsKey("api.example.com", "API.example.com", hasKey = true))
        assertFalse(CleanupUrls.hostClearsKey("api.example.com", "other.example.com", hasKey = false))
        assertFalse(CleanupUrls.hostClearsKey(null, "other.example.com", hasKey = true))
        assertFalse(CleanupUrls.hostClearsKey("api.example.com", null, hasKey = true))
        assertFalse(CleanupUrls.hostClearsKey("api.example.com", "api.example.com", hasKey = true))
    }

    // Repair round 1, item 9: the key binds to host plus effective port.
    @Test fun bindingIsHostPlusEffectivePort() {
        assertEquals("api.example.com:443", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertEquals("api.example.com:443", CleanupUrls.bindingOf("https://API.example.com:443/v1"))
        assertEquals("api.example.com:8443", CleanupUrls.bindingOf("https://api.example.com:8443/v1"))
        assertNull(CleanupUrls.bindingOf("http://api.example.com/v1"))
        assertNull(CleanupUrls.bindingOf(""))
    }

    @Test fun portChangeClearsTheKeyBut443DoesNot() {
        val noPort = CleanupUrls.bindingOf("https://api.example.com/v1")
        assertFalse(CleanupUrls.bindingClearsKey(noPort, CleanupUrls.bindingOf("https://api.example.com:443/v2"), true))
        assertTrue(CleanupUrls.bindingClearsKey(noPort, CleanupUrls.bindingOf("https://api.example.com:8443/v1"), true))
        assertTrue(CleanupUrls.bindingClearsKey(noPort, CleanupUrls.bindingOf("https://other.example.com/v1"), true))
        assertFalse(CleanupUrls.bindingClearsKey(noPort, CleanupUrls.bindingOf("https://api.example.com:8443/v1"), false))
        assertFalse(CleanupUrls.bindingClearsKey(null, CleanupUrls.bindingOf("https://api.example.com:8443/v1"), true))
    }

    @Test fun enablingNeedsUrlModelAndKey() {
        assertTrue(CleanupUrls.canEnable("https://api.example.com/v1", "gpt-x", hasKey = true))
        assertFalse(CleanupUrls.canEnable("https://api.example.com/v1", "gpt-x", hasKey = false))
        assertFalse(CleanupUrls.canEnable("https://api.example.com/v1", "  ", hasKey = true))
        assertFalse(CleanupUrls.canEnable("http://api.example.com/v1", "gpt-x", hasKey = true))
        assertFalse(CleanupUrls.canEnable("", "gpt-x", hasKey = true))
    }
}
