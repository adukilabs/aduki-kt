package pro.aduki.android.account

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.os.Bundle
import org.json.JSONObject
import java.util.logging.Logger

/**
 * Where the account entries of this app live: the system [AccountManager] when it lets this app write, this app's own
 * private file when it does not.
 *
 * Android only lets an app write accounts of a type whose authenticator belongs to an app signed with the same key.
 * The suite's apps carry different Play App Signing keys, and another app of the publisher can register the
 * authenticator first, so for most apps on a phone `addAccountExplicitly` throws [SecurityException]. The entry is
 * then kept in this app's private storage, so signing in still works; only the sharing of entries with other apps
 * is lost (another app opens this account through the broker).
 */
internal class Store(context: Context, private val manager: Platform) {
    constructor(context: Context, manager: AccountManager) : this(context, SystemPlatform(manager))

    private val prefs = context.applicationContext.getSharedPreferences(LOCAL, Context.MODE_PRIVATE)

    fun getAccountsByType(type: String): Array<Account> {
        val system = guard(emptyArray<Account>()) { manager.getAccountsByType(type) }
        val own = prefs.all.keys.filter { name -> system.none { it.name == name } }.map { Account(it, type) }
        return system + own
    }

    fun getUserData(account: Account, key: String): String? =
        if (isOwn(account)) data(account.name).takeIf { it.has(key) }?.optString(key) else guard(null) { manager.getUserData(account, key) }

    fun setUserData(account: Account, key: String, value: String?) {
        if (isOwn(account)) {
            put(account.name, mapOf(key to value))
            return
        }
        try {
            manager.setUserData(account, key, value)
        } catch (e: SecurityException) {
            refused("setUserData", e)
            put(account.name, mapOf(key to value))
        }
    }

    fun addAccountExplicitly(account: Account, password: String?, userdata: Bundle?): Boolean {
        if (isOwn(account)) return false
        return try {
            manager.addAccountExplicitly(account, password, userdata)
        } catch (e: SecurityException) {
            refused("addAccountExplicitly", e)
            put(account.name, userdata?.keySet().orEmpty().associateWith { userdata?.getString(it) })
            true
        }
    }

    fun removeAccountExplicitly(account: Account): Boolean {
        val had = prefs.contains(account.name)
        prefs.edit().remove(account.name).commit()
        return guard(false) { manager.removeAccountExplicitly(account) } || had
    }

    fun getPassword(account: Account): String? = guard(null) { manager.getPassword(account) }

    fun setPassword(account: Account, password: String?) = guard(Unit) { manager.setPassword(account, password) }

    fun peekAuthToken(account: Account, type: String): String? = guard(null) { manager.peekAuthToken(account, type) }

    fun setAuthToken(account: Account, type: String, token: String?) = guard(Unit) { manager.setAuthToken(account, type, token) }

    fun invalidateAuthToken(type: String, token: String?) = guard(Unit) { manager.invalidateAuthToken(type, token) }

    private fun isOwn(account: Account): Boolean = prefs.contains(account.name)

    private fun data(name: String): JSONObject = runCatching { JSONObject(prefs.getString(name, null).orEmpty()) }.getOrDefault(JSONObject())

    private fun put(name: String, values: Map<String, String?>) {
        val json = data(name)
        values.forEach { (k, v) -> if (v == null) json.remove(k) else json.put(k, v) }
        prefs.edit().putString(name, json.toString()).commit()
    }

    private fun <T> guard(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        refused("read", e)
        fallback
    }

    private fun refused(action: String, e: SecurityException) {
        LOG.warning("AccountManager refused $action for ${Accounts.TYPE}; this app keeps its accounts privately: ${e.message}")
    }

    private companion object {
        const val LOCAL = "pro.aduki.account.local"
        val LOG: Logger = Logger.getLogger("pro.aduki")
    }
}

/** The calls [Store] makes on the system account manager; the seam tests replace. */
internal interface Platform {
    fun getAccountsByType(type: String): Array<Account>
    fun getUserData(account: Account, key: String): String?
    fun setUserData(account: Account, key: String, value: String?)
    fun addAccountExplicitly(account: Account, password: String?, userdata: Bundle?): Boolean
    fun removeAccountExplicitly(account: Account): Boolean
    fun getPassword(account: Account): String?
    fun setPassword(account: Account, password: String?)
    fun peekAuthToken(account: Account, type: String): String?
    fun setAuthToken(account: Account, type: String, token: String?)
    fun invalidateAuthToken(type: String, token: String?)
}

internal class SystemPlatform(private val m: AccountManager) : Platform {
    override fun getAccountsByType(type: String): Array<Account> = m.getAccountsByType(type)
    override fun getUserData(account: Account, key: String): String? = m.getUserData(account, key)
    override fun setUserData(account: Account, key: String, value: String?) = m.setUserData(account, key, value)
    override fun addAccountExplicitly(account: Account, password: String?, userdata: Bundle?): Boolean =
        m.addAccountExplicitly(account, password, userdata)
    override fun removeAccountExplicitly(account: Account): Boolean = m.removeAccountExplicitly(account)
    override fun getPassword(account: Account): String? = m.getPassword(account)
    override fun setPassword(account: Account, password: String?) = m.setPassword(account, password)
    override fun peekAuthToken(account: Account, type: String): String? = m.peekAuthToken(account, type)
    override fun setAuthToken(account: Account, type: String, token: String?) = m.setAuthToken(account, type, token)
    override fun invalidateAuthToken(type: String, token: String?) = m.invalidateAuthToken(type, token)
}
