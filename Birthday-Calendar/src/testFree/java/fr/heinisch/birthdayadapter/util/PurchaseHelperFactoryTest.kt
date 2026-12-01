package fr.heinisch.birthdayadapter.util

import org.junit.Assert.assertSame
import org.junit.Test

class PurchaseHelperFactoryTest {

    @Test
    fun testFactoryReturnsSharedInstance() {
        assertSame(PurchaseHelperFactory.create(), PurchaseHelperFactory.create())
    }
}
