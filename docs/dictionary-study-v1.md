# Dictionary study v1

References: Anki manual (https://docs.ankiweb.net/studying.html and https://docs.ankiweb.net/deck-options.html), LinguaCafe usage wiki (https://github.com/simjanos-dev/LinguaCafe/wiki/3.-Usage-and-features), LTWF author instructions (https://learnthesewordsfirst.com/about/how-to-use-this-dictionary.html).

- Learn: ordered course records, front/back recall, audio on card entry, explicit lookup, previous/next, self-rating.
- Review: due-only session using existing Fsrs6 implementation; Again=1, Hard=2, Good=3. Hard means difficult successful recall, not forgotten. Rated is not mastered.
- Listen: audio-first, reveal word and meaning; Speak: say aloud then compare with reference. No speech recognition or objective score.
- Test: existing English snapshot meaning practice; unreviewed distractors, not a standardized exam. LTWF original tests and illustrations remain on author website.
- Explore: existing recursive tabs. Study-mode word tap speaks/selects, explicit Look up opens child tab.
- Course cursor and meaning self-review memory are local, separate from legacy quiz events; no author-hosted text is uploaded. Standard card memory is keyed by entry/sense, original records by source record ID. No migration of old practice scores or new cross-device sync yet.
- Validation: JVM tests for due ordering, stable cursor, original order. Android UI and speech runtime verification required before calling this accepted.
