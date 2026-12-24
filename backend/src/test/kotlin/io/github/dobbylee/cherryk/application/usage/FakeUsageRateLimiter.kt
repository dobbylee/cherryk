package io.github.dobbylee.cherryk.application.usage

class FakeUsageRateLimiter(
    private val events: MutableList<String> = mutableListOf(),
    var rejectWithRetryAfterSeconds: Long? = null,
) : UsageRateLimiter {
    override fun acquire(
        userId: Long,
        feature: UsageFeature,
    ) {
        events += "rate_limit"
        rejectWithRetryAfterSeconds?.let { throw UsageRateLimitedException(feature, it) }
    }
}
