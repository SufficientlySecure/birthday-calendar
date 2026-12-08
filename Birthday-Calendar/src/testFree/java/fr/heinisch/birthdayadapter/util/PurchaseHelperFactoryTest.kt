package fr.heinisch.birthdayadapter.util

import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PurchaseHelperFactoryTest {

    @Test
    fun testFactoryReturnsSharedInstance() {
        assertSame(PurchaseHelperFactory.create(), PurchaseHelperFactory.create())
    }
}
