# Listening and vocabulary practice: reuse boundary

Both screens use `PracticeRecallInput` (native text field / keyboard dictation, success styling), the lexical normalization in `ListeningRecallCheck`, and `PracticeAdvanceAfterFeedback` (visible feedback before a cancellable advance). Keep these common rather than creating a parallel vocabulary UI for input or feedback.

| Boundary | Listening | Vocabulary |
| --- | --- | --- |
| Audio prompt | Existing sentence or timed media clip and its playback controls | Word audio via the local word audio/cache path; example audio is optional |
| Answer rule | Whole sentence; keep existing contraction/number equivalences, partial hints and soft-pass behavior | Target spelling or whole keyword; ignore punctuation/spacing without accepting word fragments or homophone spellings |
| After text matches | Use existing next-item preference; preserve the existing hint/retry policy | Stay on this word and show four meanings; wrong choice stays, correct choice advances after feedback |
| Progress | Sentence drafts, attempts and listening review | Existing vocabulary course cursor and completion; don't store a spelling submission as a listening attempt |

Regression checklist for changes to the shared surface: enter from both routes; verify playback starts on the correct item, text keyboard/dictation, punctuation tolerance, visible feedback, first wrong answer staying put, selecting the right meaning advancing once, and leaving during feedback never advancing the old item. Treat emulator/test doubles and installed-device audio checks as separate evidence.
