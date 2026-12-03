package com.aisummarypodcast.agent

import com.aisummarypodcast.podcast.PodcastAccess
import com.aisummarypodcast.podcast.toResponse
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Sandbox episode runs orchestrated by the Spring AI Agent graph (experimental). Each call returns
 * 202 with the episode at once; the run continues in the background. A graph run is always a
 * sandbox run: nothing it produces is sent to TTS, published or consumed.
 */
@RestController
@RequestMapping("/users/{userId}/podcasts/{podcastId}/graph-runs")
class EpisodeGraphController(
    private val podcastAccess: PodcastAccess,
    private val episodeGraphRunner: EpisodeGraphRunner
) {

    /** Starts a graph run on the podcast's current window. */
    @PostMapping
    fun start(@PathVariable userId: String, @PathVariable podcastId: String): ResponseEntity<Any> {
        val podcast = podcastAccess.podcast(userId, podcastId)
        return ResponseEntity.accepted().body(episodeGraphRunner.startInBackground(podcast).toResponse())
    }

    /** Starts a graph run that recomposes [episodeId]'s article set, as an experiment run does. */
    @PostMapping("/from-episode/{episodeId}")
    fun startFromEpisode(
        @PathVariable userId: String,
        @PathVariable podcastId: String,
        @PathVariable episodeId: Long
    ): ResponseEntity<Any> {
        val podcast = podcastAccess.podcast(userId, podcastId)
        val source = podcastAccess.episode(userId, podcastId, episodeId)
        return ResponseEntity.accepted().body(episodeGraphRunner.startFromEpisodeInBackground(podcast, source).toResponse())
    }

    /** Resumes a failed graph run after its last completed stage; 409 for any other episode. */
    @PostMapping("/{episodeId}/resume")
    fun resume(
        @PathVariable userId: String,
        @PathVariable podcastId: String,
        @PathVariable episodeId: Long
    ): ResponseEntity<Any> {
        val podcast = podcastAccess.podcast(userId, podcastId)
        val episode = podcastAccess.episode(userId, podcastId, episodeId)
        return ResponseEntity.accepted().body(episodeGraphRunner.resumeInBackground(podcast, episode).toResponse())
    }

    /** Resumes a graph run paused for review with the reviewer's decision; 409 for any other episode. */
    @PostMapping("/{episodeId}/review")
    fun review(
        @PathVariable userId: String,
        @PathVariable podcastId: String,
        @PathVariable episodeId: Long,
        @RequestBody request: GraphReviewRequest
    ): ResponseEntity<Any> {
        val podcast = podcastAccess.podcast(userId, podcastId)
        val episode = podcastAccess.episode(userId, podcastId, episodeId)
        return ResponseEntity.accepted().body(episodeGraphRunner.reviewInBackground(podcast, episode, request.approved).toResponse())
    }
}
