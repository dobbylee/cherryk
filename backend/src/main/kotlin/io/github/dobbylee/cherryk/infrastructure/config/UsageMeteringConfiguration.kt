package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.application.usage.DailyUsageLimitPolicy
import io.github.dobbylee.cherryk.application.usage.GlobalDailyUsageLimitPolicy
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitPolicy
import io.github.dobbylee.cherryk.application.usage.UsageRateLimiter
import io.github.dobbylee.cherryk.infrastructure.ratelimit.InMemoryUsageRateLimiter
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@ConfigurationProperties("cherryk.usage")
data class UsageMeteringProperties(
    val dailyLimits: Map<String, Long> = emptyMap(),
    val globalDailyLimits: Map<String, Long> = emptyMap(),
    val rateLimitsPerMinute: Map<String, Long> = emptyMap(),
) {
    init {
        require(dailyLimits.values.all { it >= 0 }) {
            "Daily usage limits must be non-negative."
        }
        require(globalDailyLimits.values.all { it >= 0 }) {
            "Global daily usage limits must be non-negative."
        }
        require(rateLimitsPerMinute.values.all { it >= 0 }) {
            "Usage rate limits must be non-negative."
        }
    }
}

@Configuration
@EnableConfigurationProperties(UsageMeteringProperties::class)
class UsageMeteringConfiguration {
    @Bean
    fun dailyUsageLimitPolicy(properties: UsageMeteringProperties): DailyUsageLimitPolicy =
        DailyUsageLimitPolicy { feature: UsageFeature ->
            properties.dailyLimits[feature.databaseValue] ?: 0
        }

    @Bean
    fun globalDailyUsageLimitPolicy(properties: UsageMeteringProperties): GlobalDailyUsageLimitPolicy =
        GlobalDailyUsageLimitPolicy { feature: UsageFeature ->
            properties.globalDailyLimits[feature.databaseValue] ?: 0
        }

    @Bean
    fun usageRateLimitPolicy(properties: UsageMeteringProperties): UsageRateLimitPolicy =
        UsageRateLimitPolicy { feature: UsageFeature ->
            properties.rateLimitsPerMinute[feature.databaseValue] ?: 0
        }

    @Bean
    fun usageRateLimiter(
        policy: UsageRateLimitPolicy,
        clock: Clock,
    ): UsageRateLimiter = InMemoryUsageRateLimiter(policy, clock)
}
