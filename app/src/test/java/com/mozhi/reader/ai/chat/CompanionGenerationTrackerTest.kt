package com.mozhi.reader.ai.chat

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionGenerationTrackerTest {

    @Test fun anyActiveTracksEveryConversation() = runBlocking {
        val tracker = CompanionGenerationTracker()
        assertFalse(tracker.isAnyActive())
        assertFalse(tracker.observeAnyActive().first())

        tracker.begin(1, Job())
        assertTrue(tracker.isAnyActive())
        assertTrue(tracker.observeAnyActive().first())

        tracker.begin(2, Job())
        assertTrue(tracker.isAnyActive())
        assertTrue(tracker.observeAnyActive().first())

        tracker.end(1)
        assertTrue(tracker.isAnyActive())
        assertTrue(tracker.observeAnyActive().first())

        tracker.end(2)
        assertFalse(tracker.isAnyActive())
        assertFalse(tracker.observeAnyActive().first())
    }

    @Test fun cancelAllCancelsEveryJobAndClearsRegistry() = runBlocking {
        val tracker = CompanionGenerationTracker()
        val first = Job()
        val second = Job()
        tracker.begin(1, first)
        tracker.begin(2, second)

        tracker.cancelAll()

        assertTrue(first.isCancelled)
        assertTrue(second.isCancelled)
        assertFalse(tracker.isActive(1))
        assertFalse(tracker.isActive(2))
        assertFalse(tracker.isAnyActive())
        assertFalse(tracker.observeAnyActive().first())
    }

    @Test fun cancelStillTargetsOnlyOneConversation() = runBlocking {
        val tracker = CompanionGenerationTracker()
        val first = Job()
        val second = Job()
        tracker.begin(1, first)
        tracker.begin(2, second)

        assertTrue(tracker.cancel(1))

        assertTrue(first.isCancelled)
        assertFalse(second.isCancelled)
        assertTrue(tracker.isAnyActive())
    }
}
