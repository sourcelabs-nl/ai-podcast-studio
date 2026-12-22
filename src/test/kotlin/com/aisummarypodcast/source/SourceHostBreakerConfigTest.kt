package com.aisummarypodcast.source

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.boot.convert.DurationStyle
import org.springframework.core.io.FileSystemResource
import java.time.Duration

/**
 * Reads the shipped `source-host` breaker config from application.yaml, because the other breaker
 * tests build their own config and cannot see what production actually runs with.
 */
class SourceHostBreakerConfigTest {

    /** The longest a recovered host may stay skipped before its breaker probes it again. */
    private val maxProbeInterval = Duration.ofMinutes(5)

    @Test
    fun `an open host breaker probes the host again within five minutes`() {
        val properties = YamlPropertiesFactoryBean()
            .apply { setResources(FileSystemResource("src/main/resources/application.yaml")) }
            .getObject()!!
        val wait = DurationStyle.detectAndParse(
            properties.getProperty("resilience4j.circuitbreaker.configs.source-host.wait-duration-in-open-state")
        )

        assertTrue(
            wait <= maxProbeInterval,
            "breaker stays open for $wait, so a host that recovers is skipped for longer than $maxProbeInterval"
        )
    }
}
