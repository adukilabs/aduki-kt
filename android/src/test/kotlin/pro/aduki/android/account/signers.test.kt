package pro.aduki.android.account

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The mixed-signature cases (#161): the suite's apps installed from Play are
 * each signed with their own key, so `Signers` and `Callers` must admit a
 * sibling by a pinned certificate in every form an owner may write it, and
 * nothing else. [SiblingSharing] says when the broker can be bound (#160).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignersTest {
    private lateinit var context: Context
    private val upload = Signature(ByteArray(64) { 7 })
    private val mailPlay = Signature(ByteArray(64) { 1 })
    private val calendarPlay = Signature(ByteArray(64) { 2 })
    private val contactsPlay = Signature(ByteArray(64) { 3 })
    private val stranger = Signature(ByteArray(64) { 4 })

    private val suite = listOf(MAIL, CALENDAR, CONTACTS)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        Signers.forgetWarnings()
        val own = context.packageManager.getPackageInfo(context.packageName, 0)
        own.signatures = arrayOf(upload)
        shadowOf(context.packageManager).installPackage(own)
    }

    private fun install(pkg: String, uid: Int, vararg signatures: Signature) {
        val info = PackageInfo().apply {
            packageName = pkg
            this.signatures = arrayOf(*signatures)
            applicationInfo = ApplicationInfo().apply { packageName = pkg; this.uid = uid }
        }
        shadowOf(context.packageManager).installPackage(info)
        shadowOf(context.packageManager).setPackagesForUid(uid, pkg)
    }

    private fun hex(signature: Signature) = Signers.sha256(signature.toByteArray())
    private fun colons(signature: Signature) = hex(signature).chunked(2).joinToString(":")

    @Test
    fun threeAppsWithThreeKeysAdmitEachOtherOnlyByTheirPinnedCertificates() {
        install(MAIL, 30_001, mailPlay)
        install(CALENDAR, 30_002, calendarPlay)
        install(CONTACTS, 30_003, contactsPlay)
        val all = listOf(colons(mailPlay).uppercase(), hex(calendarPlay), colons(contactsPlay).lowercase())
        val callers = Callers(context, suite, Signers(context, all))
        assertEquals(MAIL, callers.admit(30_001))
        assertEquals(CALENDAR, callers.admit(30_002))
        assertEquals(CONTACTS, callers.admit(30_003))

        val partial = Callers(context, suite, Signers(context, listOf(hex(mailPlay))))
        assertEquals("the one pinned sibling is admitted", MAIL, partial.admit(30_001))
        assertNull("a sibling whose certificate is missing from the list is refused", partial.admit(30_002))
        assertNull(partial.admit(30_003))
    }

    @Test
    fun aDigestIsReadInAnyCaseWithOrWithoutColonsAndSpaces() {
        install(CONTACTS, 30_003, contactsPlay)
        for (form in listOf(hex(contactsPlay), hex(contactsPlay).uppercase(), colons(contactsPlay), colons(contactsPlay).uppercase(), "  ${colons(contactsPlay)}\n")) {
            assertTrue("form $form", Signers(context, listOf(form)).trusted(CONTACTS))
        }
    }

    @Test
    fun malformedPinsAdmitNobody() {
        install(CONTACTS, 30_003, contactsPlay)
        val bad = listOf("", "   ", hex(contactsPlay).drop(2), hex(contactsPlay) + "00", "zz" + hex(contactsPlay).drop(2), "SHA256:" + hex(contactsPlay))
        val signers = Signers(context, bad)
        assertFalse(signers.trusted(CONTACTS))
        assertNull(Callers(context, suite, signers).admit(30_003))
    }

    @Test
    fun noPinsMeansSameSignatureOnly() {
        install(MAIL, 30_001, upload)
        install(CONTACTS, 30_003, contactsPlay)
        val signers = Signers(context, emptyList())
        assertTrue("signed like this app", signers.trusted(MAIL))
        assertFalse("another key, nothing pinned", signers.trusted(CONTACTS))
        val callers = Callers(context, suite, signers)
        assertEquals(MAIL, callers.admit(30_001))
        assertNull(callers.admit(30_003))
    }

    @Test
    fun aMissingMetaDataEntryPinsNothing() {
        install(CONTACTS, 30_003, contactsPlay)
        assertTrue("the test app names no pro.aduki.suite.CERTS", Signers.pinnedOf(context).isEmpty())
        assertFalse(Signers(context).trusted(CONTACTS))
        assertNull(Callers(context, suite).admit(30_003))
    }

    @Test
    fun aMetaDataEntryNamingAMissingArrayPinsNothing() {
        val app = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).applicationInfo!!
        app.metaData = Bundle().apply { putInt(Signers.META, 0x7f0dead0) }
        assertEquals(0x7f0dead0, context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA).metaData.getInt(Signers.META))
        assertTrue(Signers.pinnedOf(context).isEmpty())
    }

    @Test
    fun oneOfManyPinsAdmitsAndOneOfManyCertificatesIsEnough() {
        install(CALENDAR, 30_002, stranger, calendarPlay)
        val many = listOf(hex(mailPlay), hex(contactsPlay), hex(calendarPlay))
        assertTrue("any certificate of the package against any pin", Signers(context, many).trusted(CALENDAR))
        assertFalse(Signers(context, listOf(hex(mailPlay), hex(contactsPlay))).trusted(CALENDAR))
        assertEquals(listOf(hex(stranger).uppercase(), hex(calendarPlay).uppercase()), Signers.describe(context, CALENDAR))
    }

    @Test
    fun aPinnedCertificateNeverAdmitsAPackageOutsideTheSuite() {
        install("com.example.copy", 30_009, contactsPlay)
        val signers = Signers(context, listOf(hex(contactsPlay)))
        assertTrue("trusted as a signer", signers.trusted("com.example.copy"))
        assertNull("but not a caller: it is not one of the suite's packages", Callers(context, suite, signers).admit(30_009))
    }

    @Test
    fun aNotInstalledSiblingIsNeitherTrustedNorBindable() {
        val signers = Signers(context, listOf(hex(contactsPlay)))
        assertFalse(signers.trusted(CONTACTS))
        assertFalse(signers.bindable(CONTACTS))
        assertEquals(SiblingSharing.NoSibling, signers.sharing(CONTACTS))
    }

    @Test
    fun sharingFromAndroid12() {
        install(MAIL, 30_001, upload)
        install(CALENDAR, 30_002, calendarPlay)
        install(CONTACTS, 30_003, contactsPlay)
        val signers = Signers(context, listOf(hex(calendarPlay)))
        assertEquals(SiblingSharing.Available, signers.sharing(MAIL))
        assertEquals(SiblingSharing.Available, signers.sharing(CALENDAR))
        assertEquals(SiblingSharing.NotPinned, signers.sharing(CONTACTS))
        assertEquals(SiblingSharing.Available, Accounts.siblingSharing(context, suite, signers))
        assertEquals(
            "only an unpinned sibling",
            SiblingSharing.NotPinned,
            Accounts.siblingSharing(context, listOf(CONTACTS), signers)
        )
        assertEquals(SiblingSharing.NoSibling, Accounts.siblingSharing(context, listOf(context.packageName), signers))
        assertEquals(SiblingSharing.NoSibling, Accounts.siblingSharing(context, emptyList(), signers))
    }

    @Test
    @Config(sdk = [30])
    fun belowAndroid12APinnedSiblingCannotShare() {
        install(CALENDAR, 30_002, calendarPlay)
        install(CONTACTS, 30_003, contactsPlay)
        val signers = Signers(context, listOf(hex(calendarPlay)))
        assertEquals(SiblingSharing.NeedsAndroid12, signers.sharing(CALENDAR))
        assertEquals(SiblingSharing.NotPinned, signers.sharing(CONTACTS))
        assertEquals("the closest reason wins", SiblingSharing.NeedsAndroid12, Accounts.siblingSharing(context, suite, signers))
        assertTrue("still trusted as a caller", signers.trusted(CALENDAR))

        install(MAIL, 30_001, upload)
        assertEquals("a sibling signed alike still shares", SiblingSharing.Available, Accounts.siblingSharing(context, suite, signers))
    }

    @Test
    @Config(sdk = [26])
    fun onAndroid8TheSameRulesHold() {
        install(MAIL, 30_001, upload)
        install(CALENDAR, 30_002, calendarPlay)
        val signers = Signers(context, listOf(hex(calendarPlay)))
        assertTrue(signers.trusted(CALENDAR))
        assertTrue(signers.bindable(MAIL))
        assertFalse(signers.bindable(CALENDAR))
        assertEquals(SiblingSharing.NeedsAndroid12, signers.sharing(CALENDAR))
        assertEquals(CALENDAR, Callers(context, suite, signers).admit(30_002))
    }

    @Test
    fun eachAppHasItsOwnBrokerPermission() {
        assertEquals("pro.aduki.mail.permission.ACCOUNT_ACCESS", SuiteBrokerService.permissionOf(MAIL))
        val names = suite.map(SuiteBrokerService::permissionOf)
        assertEquals("one name per package: Android lets only one package declare a name", names.size, names.toSet().size)
    }

    companion object {
        const val MAIL = "pro.aduki.mail"
        const val CALENDAR = "pro.aduki.calendar"
        const val CONTACTS = "pro.aduki.contacts"
    }
}
