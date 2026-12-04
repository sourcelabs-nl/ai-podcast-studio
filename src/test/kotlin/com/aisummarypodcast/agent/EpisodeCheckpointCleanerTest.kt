package com.aisummarypodcast.agent

import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.Podcast
import io.mockk.every
import io.mockk.mockk
import org.springframework.data.relational.core.conversion.AggregateChange
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.ai.agent.ResumeState
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore
import org.springframework.data.relational.core.mapping.event.AfterDeleteEvent
import org.springframework.data.relational.core.mapping.event.Identifier

class EpisodeCheckpointCleanerTest {

    private val store = InMemoryCheckpointStore()
    private val cleaner = EpisodeCheckpointCleaner(store)
    private val run = PipelineGraphFactory.runIdentificationOf(7L)

    private fun <T : Any> changeOf(type: Class<T>) = mockk<AggregateChange<T>> { every { entityType } returns type }

    @Test
    fun `deleting an episode removes its pipeline checkpoint`() {
        store.save(run, mockk<ResumeState>(relaxed = true))

        cleaner.onDelete(AfterDeleteEvent(Identifier.of(7L), mockk<Episode>(), changeOf(Episode::class.java)))

        assertNull(store.getLatestSnapshot(run))
    }

    @Test
    fun `deleting another aggregate leaves the checkpoint`() {
        store.save(run, mockk<ResumeState>(relaxed = true))

        cleaner.onDelete(AfterDeleteEvent(Identifier.of(7L), mockk<Podcast>(), changeOf(Podcast::class.java)))

        assertNotNull(store.getLatestSnapshot(run))
    }
}
