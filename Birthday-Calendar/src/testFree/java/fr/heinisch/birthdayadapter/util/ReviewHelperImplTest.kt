package fr.heinisch.birthdayadapter.util

import android.app.Activity
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReviewHelperImplTest {

    @Test
    fun testReviewIsRequestedAtMostOncePerInterval() {
        val now = 1_000_000_000_000L
        assertEquals(30 * 24 * 60 * 60 * 1000L, ReviewHelperImpl.MIN_INTERVAL_MS)
        assertFalse(ReviewHelperImpl.shouldRequestReview(false, 0L, now))
        assertTrue(ReviewHelperImpl.shouldRequestReview(true, 0L, now))
        assertFalse(ReviewHelperImpl.shouldRequestReview(true, now - 1_000L, now))
        assertTrue(ReviewHelperImpl.shouldRequestReview(true, now - ReviewHelperImpl.MIN_INTERVAL_MS, now))
    }

    @Test
    fun testLockedVersionDoesNotRecordARequest() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        VersionHelper.setFullVersionUnlocked(activity, false)

        ReviewHelperImpl().maybeShowReviewDialog(activity)

        val prefs = activity.getSharedPreferences(ReviewHelperImpl.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(0L, prefs.getLong(ReviewHelperImpl.PREF_LAST_REVIEW_REQUEST, 0L))
    }
}
