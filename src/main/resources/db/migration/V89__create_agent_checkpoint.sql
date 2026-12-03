-- Spring AI Agent checkpoints for graph-orchestrated runs. One row per run: the agent replaces it
-- after every completed node and deletes it when the run succeeds, so only failed or paused runs
-- keep a row.
CREATE TABLE agent_checkpoint (
    session_id TEXT NOT NULL,
    run_id TEXT NOT NULL,
    resume_state_json TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (session_id, run_id)
);
