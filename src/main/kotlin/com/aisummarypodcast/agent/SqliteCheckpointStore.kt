package com.aisummarypodcast.agent

import org.springframework.ai.agent.ResumeState
import org.springframework.ai.agent.RunIdentification
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

/**
 * Durable [CheckpointStore] for Spring AI Agent runs, so a graph run that crashed or paused for
 * review survives an application restart. The library ships only in-memory and file stores.
 *
 * The agent saves after every completed node and deletes the row when the run succeeds.
 */
@Repository
class SqliteCheckpointStore(
    private val jdbcClient: JdbcClient,
    private val jsonMapper: JsonMapper
) : CheckpointStore {

    override fun save(run: RunIdentification, state: ResumeState) {
        jdbcClient.sql(
            """
            INSERT OR REPLACE INTO agent_checkpoint (session_id, run_id, resume_state_json, updated_at)
            VALUES (:sessionId, :runId, :json, :updatedAt)
            """.trimIndent()
        )
            .param("sessionId", run.sessionId())
            .param("runId", run.runId())
            .param("json", jsonMapper.writerFor(ResumeState::class.java).writeValueAsString(state))
            .param("updatedAt", Instant.now().toString())
            .update()
    }

    override fun getLatestSnapshot(run: RunIdentification): ResumeState? =
        jdbcClient.sql(
            "SELECT resume_state_json FROM agent_checkpoint WHERE session_id = :sessionId AND run_id = :runId"
        )
            .param("sessionId", run.sessionId())
            .param("runId", run.runId())
            .query(String::class.java)
            .optional()
            .map { jsonMapper.readValue(it, ResumeState::class.java) }
            .orElse(null)

    override fun delete(run: RunIdentification) {
        jdbcClient.sql("DELETE FROM agent_checkpoint WHERE session_id = :sessionId AND run_id = :runId")
            .param("sessionId", run.sessionId())
            .param("runId", run.runId())
            .update()
    }
}
