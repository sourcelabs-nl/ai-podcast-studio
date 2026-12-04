package com.aisummarypodcast.agent

import com.aisummarypodcast.store.Episode
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.data.relational.core.mapping.event.AfterDeleteEvent
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Removes the pipeline checkpoint of a deleted episode, whichever path deleted it, so a run that
 * failed and was never retried does not outlive its episode.
 */
@Component
class EpisodeCheckpointCleaner(private val checkpointStore: CheckpointStore) {

    /** After commit, so a rolled-back delete keeps its checkpoint; without a transaction, at once. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onDelete(event: AfterDeleteEvent<*>) {
        if (event.type != Episode::class.java) return
        val episodeId = event.id.value as? Long ?: return
        checkpointStore.delete(PipelineGraphFactory.runIdentificationOf(episodeId))
    }
}
