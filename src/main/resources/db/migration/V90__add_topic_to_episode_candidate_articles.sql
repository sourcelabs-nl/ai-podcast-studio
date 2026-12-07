-- The dedup cluster topic each candidate was placed in, selected or not. Counting candidates (and
-- their distinct sources) per topic gives a topic's real size, which the three-article selection
-- cap hides. Null for a candidate the already-covered gate excluded before clustering.
ALTER TABLE episode_candidate_articles ADD COLUMN topic TEXT;
