package pro.aduki.android.account

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.IBinder
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import pro.aduki.core.errors.AdukiException
import pro.aduki.crypto.dpop.Software
import pro.aduki.net.http.Handoff

/**
 * The broker's caller check has no bypass (plan section 10.2): a sibling
 * package signed with another certificate, or an unknown package, is refused
 * before the app is asked for anything.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrokerTest {
    private lateinit var context: Context
    private val release = Signature(ByteArray(64) { 7 })
    private val debug = Signature(ByteArray(64) { 9 })

    /** The provider under test: answers for one account, records what it was asked. */
    class Provider : SuiteBrokerService() {
        override val packages = listOf(MAIL, CALENDAR, CONTACTS)
        val asked = mutableListOf<Triple<String, String, String>>()
        val removals = mutableListOf<String>()
        override suspend fun removed(hex: String) {
            removals += hex
        }
        override suspend fun hasSession(hex: String) = hex == "00a1"
        override suspend fun handoff(hex: String, target: String, jkt: String): Handoff? {
            asked += Triple(hex, target, jkt)
            return if (hex == "00a1") Handoff("adkh_$target", System.currentTimeMillis() / 1000 + 120) else null
        }
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        sign(context.packageName, release)
        install(CALENDAR, 20_001, release)
        install(MAIL, 20_002, debug)
        install("com.evil.app", 20_003, release)
    }

    private fun install(pkg: String, uid: Int, signature: Signature) {
        val info = PackageInfo().apply {
            packageName = pkg
            signatures = arrayOf(signature)
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = pkg; this.uid = uid }
        }
        shadowOf(context.packageManager).installPackage(info)
        shadowOf(context.packageManager).setPackagesForUid(uid, pkg)
    }

    private fun sign(pkg: String, signature: Signature) {
        val info = context.packageManager.getPackageInfo(pkg, 0)
        info.signatures = arrayOf(signature)
        shadowOf(context.packageManager).installPackage(info)
    }

    private fun handoff(binder: IBinder, hex: String, jkt: String): Pair<Int, String?> {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        data.writeInterfaceToken(SuiteBrokerService.DESCRIPTOR)
        data.writeString(hex)
        data.writeString(jkt)
        binder.transact(SuiteBrokerService.HANDOFF, data, reply, 0)
        reply.setDataPosition(0)
        val status = reply.readInt()
        val code = if (status == SuiteBrokerService.OK) reply.readString() else null
        data.recycle()
        reply.recycle()
        return status to code
    }

    @Test
    fun theCallerCheckAdmitsOnlyListedPackagesWithTheSameCertificate() {
        val callers = Callers(context, listOf(MAIL, CALENDAR, CONTACTS))
        assertEquals(CALENDAR, callers.admit(20_001))
        assertNull("a sibling signed with another key (debug next to Play) is refused", callers.admit(20_002))
        assertNull("a package outside the suite is refused, however it is signed", callers.admit(20_003))
        assertNull("an unknown uid is refused", callers.admit(29_999))
    }

    @Test
    fun aSiblingWithItsOwnPlayKeyIsAdmittedOnlyWhenItsCertificateIsPinned() {
        val play = Signature(ByteArray(64) { 5 })
        install(CONTACTS, 20_004, play)
        install("com.other.app", 20_005, play)
        val pin = Signers.sha256(play.toByteArray()).chunked(2).joinToString(":").uppercase()

        assertNull("another key, not pinned: refused", Callers(context, listOf(MAIL, CALENDAR, CONTACTS)).admit(20_004))
        val pinned = Callers(context, listOf(MAIL, CALENDAR, CONTACTS), Signers(context, listOf(pin)))
        assertEquals("a pinned Play certificate (colons, upper case) is admitted", CONTACTS, pinned.admit(20_004))
        assertEquals("the same certificate still admits a sibling", CALENDAR, pinned.admit(20_001))
        assertNull("a pinned certificate does not admit a package outside the suite", pinned.admit(20_005))
        assertNull("the debug key is not pinned", pinned.admit(20_002))
        assertTrue(Signers(context, listOf(pin)).trustedUid(20_004))
        assertTrue("from Android 12 a pinned sibling can be bound", Signers(context, listOf(pin)).bindable(CONTACTS))
    }

    @Test
    @Config(sdk = [30])
    fun belowAndroid12APinnedSiblingIsTrustedButNotBound() {
        val play = Signature(ByteArray(64) { 5 })
        install(CONTACTS, 20_004, play)
        val signers = Signers(context, listOf(Signers.sha256(play.toByteArray())))
        assertTrue("the authenticator still trusts it", signers.trusted(CONTACTS))
        assertTrue("no knownSigner permission before Android 12, so no binding", !signers.bindable(CONTACTS))
        assertTrue("a sibling signed alike is still bound", signers.bindable(CALENDAR))
    }

    /** The warnings the SDK logs (`pro.aduki`) while [block] runs. */
    private fun warnings(block: () -> Unit): List<String> {
        val seen = mutableListOf<String>()
        val handler = object : java.util.logging.Handler() {
            override fun publish(r: java.util.logging.LogRecord) { if (r.level == java.util.logging.Level.WARNING) seen += r.message }
            override fun flush() {}
            override fun close() {}
        }
        val log = java.util.logging.Logger.getLogger("pro.aduki")
        log.addHandler(handler)
        try { block() } finally { log.removeHandler(handler) }
        return seen
    }

    @Test
    fun anUnpinnedSiblingLeavesOneWarningWithItsPackageAndCertificate() {
        Signers.forgetWarnings()
        val play = Signature(ByteArray(64) { 5 })
        install(CONTACTS, 20_004, play)
        val digest = Signers.sha256(play.toByteArray()).uppercase()
        assertEquals(listOf(digest), Signers.describe(context, CONTACTS))
        assertTrue("not installed: nothing", Signers.describe(context, "com.not.there").isEmpty())

        val callers = Callers(context, listOf(MAIL, CALENDAR, CONTACTS))
        val logged = warnings { repeat(3) { assertNull(callers.admit(20_004)) } }
        assertEquals("one line however often it is refused: $logged", 1, logged.size)
        assertTrue(logged.single(), CONTACTS in logged.single() && digest in logged.single())
        assertTrue("no handle or account in the line", "@" !in logged.single())

        assertTrue("a package outside the suite is not logged", warnings { assertNull(callers.admit(20_003)) }.isEmpty())
        val pinned = Callers(context, listOf(MAIL, CALENDAR, CONTACTS), Signers(context, listOf(digest)))
        assertTrue("a pinned sibling is admitted without a warning", warnings { assertEquals(CONTACTS, pinned.admit(20_004)) }.isEmpty())
    }

    @Test
    fun aPinIsSixtyFourHexCharacters() {
        assertEquals("cd320381", Signers.digest("CD:32:03:81:" + "00:".repeat(27) + "00")?.take(8))
        assertNull(Signers.digest("CD:32:03"))
        assertNull(Signers.digest("zz" + "0".repeat(62)))
    }

    @Test
    fun aSignatureMismatchIsRefusedBeforeTheAppIsAsked() {
        val controller = Robolectric.buildService(Provider::class.java).create()
        val service = controller.get()
        val binder = service.onBind(null)

        ShadowBinder.setCallingUid(20_002)
        assertEquals(SuiteBrokerService.REFUSED to null, handoff(binder, "00a1", "thumb"))
        ShadowBinder.setCallingUid(20_003)
        assertEquals(SuiteBrokerService.REFUSED, handoff(binder, "00a1", "thumb").first)
        assertTrue("no code was minted for a refused caller", service.asked.isEmpty())

        ShadowBinder.setCallingUid(20_001)
        assertEquals(SuiteBrokerService.OK to "adkh_$CALENDAR", handoff(binder, "00a1", "thumb"))
        assertEquals(Triple("00a1", CALENDAR, "thumb"), service.asked.single())
        assertEquals("no session of that account", SuiteBrokerService.NO_SESSION, handoff(binder, "00b2", "thumb").first)
        ShadowBinder.reset()
    }

    /** A fake transport: each package answers with a fixed status and code. */
    private class Fake(val answers: Map<String, Pair<Int, String?>>) : BrokerLink {
        val bound = mutableListOf<String>()
        override fun has(pkg: String) = pkg in answers
        override suspend fun <T> bind(pkg: String, block: (IBinder) -> T?): T? {
            bound += pkg
            val (status, code) = answers.getValue(pkg)
            val binder = object : android.os.Binder() {
                override fun onTransact(c: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    reply!!.writeInt(status)
                    if (status == SuiteBrokerService.OK) {
                        if (c == SuiteBrokerService.PING) reply.writeInt(1) else { reply.writeString(code); reply.writeLong(120) }
                    }
                    return true
                }
            }
            return block(binder)
        }
    }

    @Test
    fun openTriesSiblingsInTurnAndRedeemsWithItsOwnKey() = runBlocking {
        sign(MAIL, release)
        install(CONTACTS, 20_004, release)
        val fake = Fake(mapOf(MAIL to (SuiteBrokerService.NO_SESSION to null), CALENDAR to (SuiteBrokerService.OK to "c1"), CONTACTS to (SuiteBrokerService.OK to "c2")))
        val broker = SuiteBroker(context, listOf(context.packageName, MAIL, CALENDAR, CONTACTS), backoff = 0, link = fake)
        val key = Software.p256()
        val redeemed = mutableListOf<String>()
        val pull = broker.open("00a1", key) { code ->
            redeemed += code
            if (code == "c1") throw AdukiException.Unauthorized("spent", null, "auth.invalid")
            "session-from-$code"
        }
        assertEquals(SuiteBroker.Pull.Opened("session-from-c2", CONTACTS), pull)
        assertEquals("a spent code tries the next sibling", listOf("c1", "c2"), redeemed)
        assertTrue("this app is never asked", context.packageName !in fake.bound)
    }

    @Test
    fun openSaysWhyAPasswordIsNeeded() = runBlocking {
        sign(MAIL, release)
        val key = Software.p256()
        val none = SuiteBroker(context, listOf(context.packageName), backoff = 0, link = Fake(emptyMap()))
        assertEquals(SuiteBroker.Reason.NoSibling, (none.open("00a1", key) { it } as SuiteBroker.Pull.NeedsPassword).reason)

        val out = SuiteBroker(context, listOf(MAIL, CALENDAR), backoff = 0,
            link = Fake(mapOf(MAIL to (SuiteBrokerService.NO_SESSION to null), CALENDAR to (SuiteBrokerService.NO_SESSION to null))))
        assertEquals(SuiteBroker.Reason.SignedOut, (out.open("00a1", key) { it } as SuiteBroker.Pull.NeedsPassword).reason)

        val offline = SuiteBroker(context, listOf(CALENDAR), backoff = 0, link = Fake(mapOf(CALENDAR to (SuiteBrokerService.OFFLINE to null))))
        assertEquals(SuiteBroker.Reason.Offline, (offline.open("00a1", key) { it } as SuiteBroker.Pull.NeedsPassword).reason)

        // A sibling signed with another key is not even bound.
        sign(MAIL, debug)
        val fake = Fake(mapOf(MAIL to (SuiteBrokerService.OK to "c1")))
        val mismatch = SuiteBroker(context, listOf(MAIL), backoff = 0, link = fake)
        assertEquals(SuiteBroker.Reason.NoSibling, (mismatch.open("00a1", key) { it } as SuiteBroker.Pull.NeedsPassword).reason)
        assertTrue(fake.bound.isEmpty())
    }

    @Test
    fun removingAnAccountTellsTheSiblingsWhileItsEntryIsStillThere() = runBlocking {
        val directory = AccountDirectory(context)
        directory.upsert(pro.aduki.core.models.AccountProfile("00b2", "ada@acme.example", group = "g2"), linked = false)
        val seen = mutableListOf<Pair<Int, Boolean>>()
        val link = object : BrokerLink {
            override fun has(pkg: String) = pkg == CALENDAR
            override suspend fun <T> bind(pkg: String, block: (IBinder) -> T?): T? {
                val binder = object : android.os.Binder() {
                    override fun onTransact(c: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                        data.enforceInterface(SuiteBrokerService.DESCRIPTOR)
                        val first = data.readString()
                        if (c == SuiteBrokerService.REMOVED) assertEquals("00b2", first)
                        if (c == SuiteBrokerService.SIGNED_OUT) assertEquals("g2", first)
                        seen += c to (directory.find("00b2") != null)
                        reply!!.writeInt(SuiteBrokerService.OK)
                        return true
                    }
                }
                return block(binder)
            }
        }
        val broker = SuiteBroker(context, listOf(context.packageName, CALENDAR), backoff = 0, link = link)
        val center = AccountsCenter(context, directory, object : AccountsCenter.Sessions {
            override fun client(hex: String) = null
        }, broker)

        assertTrue(center.removeFromDevice("00b2"))
        assertEquals(
            "the group, then the account, both while the entry was there",
            listOf(SuiteBrokerService.SIGNED_OUT to true, SuiteBrokerService.REMOVED to true),
            seen
        )
        assertNull(directory.find("00b2"))
    }

    @Test
    fun aDeviceSignOutOfOneAccountTellsTheSiblingsItWasRemoved() = runBlocking {
        val directory = AccountDirectory(context)
        directory.upsert(pro.aduki.core.models.AccountProfile("00c3", "eve@acme.example", group = "g3"), linked = false)
        val seen = mutableListOf<Pair<Int, Boolean>>()
        val link = object : BrokerLink {
            override fun has(pkg: String) = pkg == CALENDAR
            override suspend fun <T> bind(pkg: String, block: (IBinder) -> T?): T? = block(object : android.os.Binder() {
                override fun onTransact(c: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    seen += c to (directory.find("00c3") != null)
                    reply!!.writeInt(SuiteBrokerService.OK)
                    return true
                }
            })
        }
        val center = AccountsCenter(context, directory, object : AccountsCenter.Sessions {
            override fun client(hex: String) = null
        }, SuiteBroker(context, listOf(CALENDAR), backoff = 0, link = link))

        center.signOutDevice("00c3")
        assertEquals(listOf(SuiteBrokerService.SIGNED_OUT to true, SuiteBrokerService.REMOVED to true), seen)
        assertNull(directory.find("00c3"))
    }

    @Test
    fun theRemovalNoticeReachesTheAppOnlyFromASibling() {
        val controller = Robolectric.buildService(Provider::class.java).create()
        val service = controller.get()
        val binder = service.onBind(null)
        fun removed(hex: String): Int {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            data.writeInterfaceToken(SuiteBrokerService.DESCRIPTOR)
            data.writeString(hex)
            data.writeString("")
            binder.transact(SuiteBrokerService.REMOVED, data, reply, 0)
            reply.setDataPosition(0)
            return reply.readInt().also { data.recycle(); reply.recycle() }
        }

        ShadowBinder.setCallingUid(20_002)
        assertEquals(SuiteBrokerService.REFUSED, removed("00a1"))
        assertTrue(service.removals.isEmpty())
        ShadowBinder.setCallingUid(20_001)
        assertEquals(SuiteBrokerService.OK, removed("00a1"))
        assertEquals(listOf("00a1"), service.removals)
        ShadowBinder.reset()
    }

    @Test
    fun aSiblingThatDoesNotKnowTheRemovalNoticeIsLeftOut() = runBlocking {
        sign(MAIL, release)
        // A 0.8.0 sibling: an unknown transaction is not handled (transact returns false).
        val old = object : BrokerLink {
            override fun has(pkg: String) = true
            override suspend fun <T> bind(pkg: String, block: (IBinder) -> T?): T? = block(object : android.os.Binder() {
                override fun onTransact(c: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (c == SuiteBrokerService.REMOVED) return false
                    reply!!.writeInt(SuiteBrokerService.OK)
                    return true
                }
            })
        }
        val broker = SuiteBroker(context, listOf(MAIL, CALENDAR), backoff = 0, link = old)
        assertTrue(broker.removed("00a1").isEmpty())
        val current = SuiteBroker(context, listOf(MAIL, CALENDAR), backoff = 0, link = Fake(mapOf(MAIL to (SuiteBrokerService.OK to null), CALENDAR to (SuiteBrokerService.OK to null))))
        assertEquals(listOf(MAIL, CALENDAR), current.removed("00a1"))
    }

    companion object {
        const val MAIL = "pro.aduki.mail"
        const val CALENDAR = "pro.aduki.calendar"
        const val CONTACTS = "pro.aduki.contacts"
    }
}
