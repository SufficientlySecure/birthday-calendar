package fr.heinisch.birthdayadapter.service

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fr.heinisch.birthdayadapter.R
import fr.heinisch.birthdayadapter.util.AccountRemovalMarker
import fr.heinisch.birthdayadapter.util.Constants
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AccountAuthenticatorTest {

    @Test
    fun testRemovalIsAllowedAndRemembered() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AccountRemovalMarker.clear(context)
        assertFalse(AccountRemovalMarker.wasRemoved(context))

        val authenticator = AccountAuthenticatorService.Authenticator(context)
        val account = Account(Constants.getAccountName(context), context.getString(R.string.account_type))
        val result = authenticator.getAccountRemovalAllowed(null, account)

        assertTrue(result.getBoolean(AccountManager.KEY_BOOLEAN_RESULT))
        assertTrue(AccountRemovalMarker.wasRemoved(context))
    }
}
