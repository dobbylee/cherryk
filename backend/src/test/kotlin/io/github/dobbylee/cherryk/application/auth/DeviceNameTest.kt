package io.github.dobbylee.cherryk.application.auth

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class DeviceNameTest {
    @Test
    fun `known browsers and systems are summarized`() {
        val webKit = "AppleWebKit/537.36 (KHTML, like Gecko)"
        mapOf(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) $webKit Chrome/143.0.0.0 Safari/537.36" to
                "Chrome on macOS",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) $webKit Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0" to
                "Edge on Windows",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) $webKit Chrome/143.0.0.0 Safari/537.36 OPR/125.0.0.0" to
                "Opera on Windows",
            "Mozilla/5.0 (Linux; Android 15; SM-S931N) $webKit SamsungBrowser/29.0 Chrome/136.0.0.0 Mobile Safari/537.36" to
                "Samsung Internet on Android",
            "Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) $webKit Chrome/143.0.0.0 Safari/537.36" to
                "Chrome on ChromeOS",
            "Mozilla/5.0 (X11; Linux x86_64; rv:146.0) Gecko/20100101 Firefox/146.0" to
                "Firefox on Linux",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 26_2 like Mac OS X) $webKit Version/26.2 Mobile/15E148 Safari/604.1" to
                "Safari on iOS",
            "Mozilla/5.0 (iPad; CPU OS 26_2 like Mac OS X) $webKit CriOS/143.0.0.0 Mobile/15E148 Safari/604.1" to
                "Chrome on iPadOS",
        ).forEach { (userAgent, expected) -> assertEquals(expected, DeviceName.fromUserAgent(userAgent).value) }
    }

    @Test
    fun `anything else is an unknown device and is not copied`() {
        listOf(null, "", "curl/8.7.1", "learner@example.com", "Chrome/143.0.0.0 on MyOwnDevice").forEach {
            assertEquals("Unknown device", DeviceName.fromUserAgent(it).value)
        }
    }
}
