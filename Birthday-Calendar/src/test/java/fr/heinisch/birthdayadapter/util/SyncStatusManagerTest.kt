package fr.heinisch.birthdayadapter.util

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SyncStatusManagerTest {

    private fun isSyncing(): Boolean? {
        shadowOf(Looper.getMainLooper()).idle()
        return SyncStatusManager.getInstance().isSyncing().value
    }

    @Test
    fun testSpinnerStaysVisibleUntilTheLastSyncFinishes() {
        val manager = SyncStatusManager.getInstance()

        manager.syncStarted()
        manager.syncStarted()
        assertEquals(true, isSyncing())

        // The first of two overlapping workers finishes
        manager.syncFinished()
        assertEquals(true, isSyncing())

        manager.syncFinished()
        assertEquals(false, isSyncing())

        // Extra finish calls never make the counter negative
        manager.syncFinished()
        manager.syncStarted()
        assertEquals(true, isSyncing())
        manager.syncFinished()
        assertEquals(false, isSyncing())
    }
}
