package com.aisummarypodcast.agent

import com.aisummarypodcast.podcast.EpisodeStatusNotAllowedException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** Maps the graph-run endpoints' state conflicts to 409. */
@RestControllerAdvice(assignableTypes = [EpisodeGraphController::class])
class EpisodeGraphExceptionHandler {

    @ExceptionHandler(EpisodeStatusNotAllowedException::class)
    fun handleStatusConflict(e: EpisodeStatusNotAllowedException): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("error" to e.message))
}
