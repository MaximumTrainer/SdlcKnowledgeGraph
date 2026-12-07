package com.repodatagraph.domain.exception

/**
 * A change feed cursor older than the log (#76, FR3): the events after it have been trimmed, so a
 * client reading on from it would miss them. Answered 410 with where the log now begins, so the
 * client resyncs rather than carries on with a hole in what it knows.
 */
class CursorExpiredException(
    val cursor: Long,
    val oldestSequence: Long,
) : RuntimeException("cursor $cursor is older than the change log, which begins at $oldestSequence")
