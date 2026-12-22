package com.aisummarypodcast.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.core.io.FileSystemResource
import tools.jackson.databind.json.JsonMapper
import java.io.File

/**
 * The API has no login, and the dashboard forwards every request to it. Reads the shipped
 * configuration, so neither can start listening on the network unnoticed.
 */
class LocalOnlyBindingTest {

    @Test
    fun `the backend listens on loopback only`() {
        val properties = YamlPropertiesFactoryBean()
            .apply { setResources(FileSystemResource("src/main/resources/application.yaml")) }
            .getObject()!!

        assertEquals("127.0.0.1", properties.getProperty("server.address"))
    }

    @Test
    fun `the dashboard listens on loopback only`() {
        val scripts = JsonMapper.builder().build().readTree(File("frontend/package.json")).get("scripts")

        for (name in listOf("dev", "start")) {
            val command = scripts.get(name).asString()
            assertTrue(command.endsWith("-H 127.0.0.1"), "npm run $name does not bind to loopback: $command")
        }
    }
}
