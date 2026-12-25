package io.github.dobbylee.cherryk.application.auth

/**
 * A device label such as "Chrome on macOS". It can only be built from fixed
 * browser and system names, so a raw user agent never reaches storage.
 */
class DeviceName private constructor(
    val value: String,
) {
    override fun toString(): String = value

    companion object {
        val UNKNOWN = DeviceName("Unknown device")

        // The first match wins: most browsers also claim to be Chrome or Safari.
        private val BROWSERS =
            listOf(
                "Edg/" to "Edge",
                "EdgA/" to "Edge",
                "EdgiOS/" to "Edge",
                "OPR/" to "Opera",
                "SamsungBrowser/" to "Samsung Internet",
                "Firefox/" to "Firefox",
                "FxiOS/" to "Firefox",
                "CriOS/" to "Chrome",
                "Chrome/" to "Chrome",
                "Safari/" to "Safari",
            )

        // iPhones also mention Mac OS X, and Android also mentions Linux.
        private val SYSTEMS =
            listOf(
                "iPhone" to "iOS",
                "iPad" to "iPadOS",
                "Android" to "Android",
                "Windows NT" to "Windows",
                "CrOS" to "ChromeOS",
                "Macintosh" to "macOS",
                "Linux" to "Linux",
            )

        fun fromUserAgent(userAgent: String?): DeviceName {
            val browser = BROWSERS.nameIn(userAgent) ?: return UNKNOWN
            val system = SYSTEMS.nameIn(userAgent) ?: return UNKNOWN
            return DeviceName("$browser on $system")
        }

        private fun List<Pair<String, String>>.nameIn(userAgent: String?): String? =
            firstOrNull { (marker) -> userAgent != null && marker in userAgent }?.second
    }
}
