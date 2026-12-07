package com.agymobile.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthOutputParserTest {

    @Test
    fun `extracts standard Google PKCE OAuth URL and strips ANSI and trailing punctuation`() {
        val rawLine =
            "\u001B[36mPlease visit:\u001B[0m (https://accounts.google.com/o/oauth2/v2/auth?client_id=123&redirect_uri=http%3A%2F%2Flocalhost%3A8085&response_type=code&code_challenge=xyz&code_challenge_method=S256)."
        val extracted = OAuthOutputParser.extractOAuthUrl(rawLine)
        assertEquals(
            "https://accounts.google.com/o/oauth2/v2/auth?client_id=123&redirect_uri=http%3A%2F%2Flocalhost%3A8085&response_type=code&code_challenge=xyz&code_challenge_method=S256",
            extracted,
        )

        val v1Line = "Open: https://accounts.google.com/o/oauth2/auth?client_id=abc&scope=email"
        assertEquals(
            "https://accounts.google.com/o/oauth2/auth?client_id=abc&scope=email",
            OAuthOutputParser.extractOAuthUrl(v1Line),
        )
    }

    @Test
    fun `rejects non-Google or queryless URLs`() {
        assertNull(OAuthOutputParser.extractOAuthUrl("https://evil.example.com/o/oauth2/auth?client_id=1"))
        assertNull(OAuthOutputParser.extractOAuthUrl("https://accounts.google.com/o/oauth2/auth"))
        assertNull(OAuthOutputParser.extractOAuthUrl("Waiting for login..."))
    }

    @Test
    fun `parses Logged in as email line cleanly`() {
        assertEquals(
            "alice@gmail.com",
            OAuthOutputParser.extractLoggedInEmail("Logged in as alice@gmail.com."),
        )
        assertEquals(
            "bob.smith@company.co.uk",
            OAuthOutputParser.extractLoggedInEmail("\u001B[32m  logged in as bob.smith@company.co.uk  \u001B[0m"),
        )
        assertNull(OAuthOutputParser.extractLoggedInEmail("Authentication pending"))
    }

    @Test
    fun `extracts authorization code from raw string and full redirect URI while preserving plus signs`() {
        assertEquals(
            "4/0AanRRrtXyz+123",
            OAuthOutputParser.extractAuthorizationCode("  4/0AanRRrtXyz+123  ").getOrThrow(),
        )

        val redirectUri =
            "http://localhost:8085/callback?state=s1&code=4%2F0AanRRrtXyz%2B123%3D&scope=email%20profile#done"
        assertEquals(
            "4/0AanRRrtXyz+123=",
            OAuthOutputParser.extractAuthorizationCode(redirectUri).getOrThrow(),
        )

        // Preserves literal '+' inside code query param when unencoded
        val plusUri = "http://127.0.0.1:9999/?code=4/0A+bc&state=ok"
        assertEquals(
            "4/0A+bc",
            OAuthOutputParser.extractAuthorizationCode(plusUri).getOrThrow(),
        )
    }

    @Test
    fun `rejects OAuth error callbacks blank input and missing code`() {
        val denied = OAuthOutputParser.extractAuthorizationCode(
            "http://localhost:8085/?error=access_denied&error_description=User+denied+access",
        )
        assertTrue(denied.isFailure)
        assertTrue(denied.exceptionOrNull() is AgyAuthException)
        assertTrue(denied.exceptionOrNull()?.message?.contains("access_denied") == true)

        assertTrue(OAuthOutputParser.extractAuthorizationCode("   ").isFailure)
        assertTrue(OAuthOutputParser.extractAuthorizationCode("line1\nline2").isFailure)
        assertTrue(OAuthOutputParser.extractAuthorizationCode("http://localhost:8085/?state=only").isFailure)
    }

    @Test
    fun `masks API key hint without revealing full secret`() {
        assertEquals("API Key (••••9xYz)", OAuthOutputParser.maskApiKeyHint("AIzaSyDummySecret9xYz".toCharArray()))
        assertEquals("API Key (configured)", OAuthOutputParser.maskApiKeyHint("abc".toCharArray()))
    }
}
