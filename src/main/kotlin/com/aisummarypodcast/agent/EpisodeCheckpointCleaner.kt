package com.aisummarypodcast.agent

import com.aisummarypodcast.store.Episode
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.context.event.EventListener
import org.springframework.data.relational.core.mapping.event.AfterDeleteEvent
import org.springframework.stereotype.Component

/**
 * Removes the pipeline checkpoint of a deleted episode, whichever path deleted it, so a run that
 * failed and was never retried does not outlive its episode.
 */
@Component
class EpisodeCheckpointCleaner(private val checkpointStore: CheckpointStore) {

    @EventListener
    fun onDelete(event: AfterDeleteEvent<*>) {
        if (event.type != Episode::class.java) return
        val episodeId = event.id.value as? Long ?: return
        checkpointStore.delete(PipelineGraphFactory.runIdentificationOf(episodeId))
    }
}
