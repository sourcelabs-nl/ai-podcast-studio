package com.aisummarypodcast.agent

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.EpisodeStatusNotAllowedException
import com.aisummarypodcast.podcast.PodcastAccess
import com.aisummarypodcast.podcast.PodcastService
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.EpisodePurpose
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import com.aisummarypodcast.store.User
import com.aisummarypodcast.user.UserService
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@WebMvcTest(EpisodeGraphController::class)
@Import(PodcastAccess::class, EpisodeGraphExceptionHandler::class)
class EpisodeGraphControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @MockkBean private lateinit var userService: UserService
    @MockkBean private lateinit var podcastService: PodcastService
    @MockkBean(relaxed = true) private lateinit var episodeService: EpisodeService
    @MockkBean private lateinit var episodeGraphRunner: EpisodeGraphRunner
    @MockkBean(relaxed = true) private lateinit var appProperties: AppProperties

    private val userId = "user-1"
    private val podcastId = "podcast-1"
    private val podcast = Podcast(id = podcastId, userId = userId, name = "Test", topic = "tech")
    private val episode = Episode(
        id = 7L, podcastId = podcastId, generatedAt = "2026-12-03T00:00:00Z", scriptText = "",
        status = EpisodeStatus.GENERATING, purpose = EpisodePurpose.EXPERIMENT
    )
    private val base = "/users/$userId/podcasts/$podcastId/graph-runs"

    @BeforeEach
    fun setUp() {
        every { userService.findById(userId) } returns User(id = userId, name = "Test User")
        every { podcastService.findById(podcastId) } returns podcast
        every { episodeService.findById(7L) } returns episode
    }

    @Test
    fun `starting a graph run returns 202 with its episode`() {
        every { episodeGraphRunner.startInBackground(podcast) } returns episode

        mockMvc.perform(post(base))
            .andExpect(status().isAccepted)
            .andExpect(jsonPath("$.id").value(7))
    }

    @Test
    fun `a graph run on another user's podcast is not found`() {
        every { podcastService.findById(podcastId) } returns podcast.copy(userId = "someone-else")

        mockMvc.perform(post(base)).andExpect(status().isNotFound)
        verify(exactly = 0) { episodeGraphRunner.startInBackground(any()) }
    }

    @Test
    fun `starting a graph run on a source episode passes that episode and returns 202`() {
        every { episodeGraphRunner.startFromEpisodeInBackground(podcast, episode, null) } returns episode

        mockMvc.perform(post("$base/from-episode/7")).andExpect(status().isAccepted)
        verify { episodeGraphRunner.startFromEpisodeInBackground(podcast, episode, null) }
    }

    @Test
    fun `resuming a graph run returns 202`() {
        every { episodeGraphRunner.resumeInBackground(podcast, episode) } returns episode

        mockMvc.perform(post("$base/7/resume")).andExpect(status().isAccepted)
    }

    @Test
    fun `resuming an episode that is not a failed graph run is a conflict`() {
        every { episodeGraphRunner.resumeInBackground(podcast, episode) } throws
            EpisodeStatusNotAllowedException("Episode 7 is not a paused or failed graph run")

        mockMvc.perform(post("$base/7/resume")).andExpect(status().isConflict)
    }

    @Test
    fun `reviewing a paused graph run passes the decision and returns 202`() {
        every { episodeGraphRunner.reviewInBackground(podcast, episode, false) } returns episode

        mockMvc.perform(post("$base/7/review").contentType(MediaType.APPLICATION_JSON).content("""{"approved":false}"""))
            .andExpect(status().isAccepted)
        verify { episodeGraphRunner.reviewInBackground(podcast, episode, false) }
    }

    @Test
    fun `reviewing an episode of another podcast is not found`() {
        every { episodeService.findById(7L) } returns episode.copy(podcastId = "other-podcast")

        mockMvc.perform(post("$base/7/review").contentType(MediaType.APPLICATION_JSON).content("""{"approved":true}"""))
            .andExpect(status().isNotFound)
    }
}
