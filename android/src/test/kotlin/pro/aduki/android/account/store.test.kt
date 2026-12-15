package pro.aduki.android.account

import android.accounts.Account
import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android lets only an app signed like the authenticator's owner write accounts of a type. The suite's apps carry
 * different Play keys, so most of them are refused: their entries must live in the app's private file instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoreTest {
    private lateinit var context: Context

    /** A system account manager that refuses every write and read of another app's data, as Android does. */
    private class Refusing : Platform {
        override fun getAccountsByType(type: String): Array<Account> = emptyArray()
        override fun getUserData(account: Account, key: String): String? = throw SecurityException("not yours")
        override fun setUserData(account: Account, key: String, value: String?) = throw SecurityException("not yours")
        override fun addAccountExplicitly(account: Account, password: String?, userdata: Bundle?): Boolean =
            throw SecurityException("uid=10244, package=pro.aduki.mail cannot explicitly add accounts of type: pro.aduki.account")
        override fun removeAccountExplicitly(account: Account): Boolean = throw SecurityException("not yours")
        override fun getPassword(account: Account): String? = throw SecurityException("not yours")
        override fun setPassword(account: Account, password: String?) = throw SecurityException("not yours")
        override fun peekAuthToken(account: Account, type: String): String? = throw SecurityException("not yours")
        override fun setAuthToken(account: Account, type: String, token: String?) = throw SecurityException("not yours")
        override fun invalidateAuthToken(type: String, token: String?) = throw SecurityException("not yours")
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("pro.aduki.account.local", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun aRefusedAddKeepsTheEntryPrivately() {
        val store = Store(context, Refusing())
        val account = Account("ann@aduki.me", Accounts.TYPE)
        val data = Bundle().apply { putString("hex", "abc123"); putString("handle", "ann@aduki.me") }

        assertTrue("the add reports success so sign-in goes on", store.addAccountExplicitly(account, null, data))

        assertEquals(listOf("ann@aduki.me"), store.getAccountsByType(Accounts.TYPE).map { it.name })
        assertEquals("abc123", store.getUserData(account, "hex"))
        assertNull(store.getUserData(account, "missing"))
    }

    @Test
    fun updatesAndRemovalStayPrivate() {
        val store = Store(context, Refusing())
        val account = Account("ann@aduki.me", Accounts.TYPE)
        store.addAccountExplicitly(account, null, Bundle().apply { putString("hex", "abc123") })

        store.setUserData(account, "center", "c1")
        store.setUserData(account, "center", null)
        store.setUserData(account, "unlock", "self")

        assertNull(store.getUserData(account, "center"))
        assertEquals("self", store.getUserData(account, "unlock"))
        assertTrue(store.removeAccountExplicitly(account))
        assertTrue(store.getAccountsByType(Accounts.TYPE).isEmpty())
    }

    @Test
    fun anEntryAnotherAppOwnsReadsAsAbsentInsteadOfCrashing() {
        val store = Store(context, Refusing())
        assertNull(store.getUserData(Account("other@aduki.me", Accounts.TYPE), "hex"))
        assertNull(store.getPassword(Account("other@aduki.me", Accounts.TYPE)))
    }
}
