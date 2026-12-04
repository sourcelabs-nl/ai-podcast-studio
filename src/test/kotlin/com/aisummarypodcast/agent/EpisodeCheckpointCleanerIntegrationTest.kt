package com.aisummarypodcast.agent

import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.EpisodeArticleRepository
import com.aisummarypodcast.store.EpisodeRepository
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import com.aisummarypodcast.store.PodcastRepository
import com.aisummarypodcast.store.User
import com.aisummarypodcast.store.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.checkpoint.CheckpointFeature
import org.springframework.ai.agent.graph.graphAgent
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.junit.jupiter.api.assertThrows

/** Deleting an episode through a real transaction removes its pipeline checkpoint from SQLite. */
@SpringBootTest
class EpisodeCheckpointCleanerIntegrationTest {

    @Autowired lateinit var store: SqliteCheckpointStore
    @Autowired lateinit var jdbcClient: JdbcClient
    @Autowired lateinit var episodeService: EpisodeService
    @Autowired lateinit var episodeRepository: EpisodeRepository
    @Autowired lateinit var episodeArticleRepository: EpisodeArticleRepository
    @Autowired lateinit var podcastRepository: PodcastRepository
    @Autowired lateinit var userRepository: UserRepository

    @Test
    fun `deleting a generating episode in its transaction removes the checkpoint row`() {
        if (userRepository.findById("cp-u").isEmpty) userRepository.save(User(id = "cp-u", name = "Checkpoint"))
        if (podcastRepository.findById("cp-p").isEmpty) podcastRepository.save(Podcast(id = "cp-p", userId = "cp-u", name = "P", topic = "t"))
        val episodeId = episodeRepository.save(
            Episode(podcastId = "cp-p", generatedAt = "2026-12-04T00:00:00Z", scriptText = "", status = EpisodeStatus.GENERATING)
        ).id!!
        val run = PipelineGraphFactory.runIdentificationOf(episodeId)
        val agent = graphAgent<Long, String> {
            enable(CheckpointFeature(store))
            val first = node<Long, Long>("first") { it }
            val failing = node<Long, String>("failing") { throw IllegalStateException("crash") }
            start then first then failing then end
        }
        assertThrows<RunException> { agent.result(episodeId, run) }
        assertNotNull(store.getLatestSnapshot(run))

        episodeService.deleteGeneratingEpisode(episodeId)

        val rows = jdbcClient.sql("SELECT COUNT(*) FROM agent_checkpoint WHERE run_id = :runId")
            .param("runId", run.runId()).query(Int::class.java).single()
        assertEquals(0, rows)
    }
}
