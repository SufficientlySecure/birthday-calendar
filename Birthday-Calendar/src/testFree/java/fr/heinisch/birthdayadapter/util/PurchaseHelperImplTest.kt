package fr.heinisch.birthdayadapter.util

import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseResponseListener
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class PurchaseHelperImplTest {

    private fun result(code: Int): BillingResult =
        BillingResult.newBuilder().setResponseCode(code).build()

    private fun clientAnswering(vararg codes: Int): BillingClient {
        val client = mockk<BillingClient>(relaxed = true)
        var call = 0
        every { client.acknowledgePurchase(any(), any()) } answers {
            val code = codes[minOf(call, codes.size - 1)]
            call++
            secondArg<AcknowledgePurchaseResponseListener>().onAcknowledgePurchaseResponse(result(code))
        }
        return client
    }

    @Test
    fun testOnlyOkAndAlreadyOwnedCountAsAcknowledged() {
        assertTrue(PurchaseHelperImpl.isAcknowledgeSuccessful(BillingClient.BillingResponseCode.OK))
        assertTrue(PurchaseHelperImpl.isAcknowledgeSuccessful(BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED))
        assertFalse(PurchaseHelperImpl.isAcknowledgeSuccessful(BillingClient.BillingResponseCode.DEVELOPER_ERROR))
        assertFalse(PurchaseHelperImpl.isAcknowledgeSuccessful(BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE))
    }

    @Test
    fun testFailedAcknowledgeIsRetried() {
        val client = clientAnswering(
            BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
            BillingClient.BillingResponseCode.OK
        )
        var finished = 0

        PurchaseHelperImpl().acknowledgeWithRetry(client, "token", 1) { finished++ }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))

        verify(exactly = 2) { client.acknowledgePurchase(any(), any()) }
        assertEquals(1, finished)
    }

    @Test
    fun testAcknowledgeGivesUpAfterMaxAttempts() {
        val client = clientAnswering(BillingClient.BillingResponseCode.NETWORK_ERROR)
        var finished = 0

        PurchaseHelperImpl().acknowledgeWithRetry(client, "token", 1) { finished++ }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(1))

        verify(exactly = PurchaseHelperImpl.MAX_ACKNOWLEDGE_ATTEMPTS) { client.acknowledgePurchase(any(), any()) }
        assertEquals(1, finished)
    }
}
