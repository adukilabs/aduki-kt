package pro.aduki.android.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger

/**
 * Signers says whether another package is one of the suite's apps by its
 * signing certificate. Two ways in:
 *
 * 1. It is signed with **this app's certificate**
 *    (`PackageManager.checkSignatures` says `SIGNATURE_MATCH`): debug builds,
 *    and apps that share one key.
 * 2. Its certificate is one the app **pins**: Play App Signing gives each app
 *    its own key, so Play installs of the suite never match each other. The
 *    app lists the suite's Play certificates (SHA-256) in a string array and
 *    names it in its manifest:
 *    ```xml
 *    <meta-data android:name="pro.aduki.suite.CERTS" android:resource="@array/suite_certs" />
 *    ```
 *    The same array can be the `android:knownCerts` of the suite's
 *    `signature|knownSigner` permission (Android 12 and later).
 *
 * A digest is hex, any case, with or without colons
 * (`CD:32:03:81:…` or `cd320381…`). Nothing else is trusted: there is no
 * debug or test bypass.
 */
class Signers(context: Context, pinned: Collection<String> = pinnedOf(context)) {
    private val pm: PackageManager = context.packageManager
    private val own: String = context.packageName
    private val pins: Set<String> = pinned.mapNotNull(::digest).toSet()

    /** True when [pkg] is installed and signed like this app, or with a pinned certificate. */
    fun trusted(pkg: String): Boolean = same(pkg) || pinned(pkg)

    /**
     * True when this app can bind to [pkg]'s broker: signed alike, or, from
     * Android 12, with a pinned certificate (the `knownSigner` permission).
     * Below Android 12 the system grants the permission only to the same
     * signature, so a pinned sibling cannot be bound there.
     */
    fun bindable(pkg: String): Boolean =
        same(pkg) || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && pinned(pkg))

    /**
     * Whether this app can share sign-in with [pkg] through its broker
     * ([SiblingSharing]): not installed, signed alike, pinned (bound only from
     * Android 12), or signed with a certificate that is not pinned.
     */
    fun sharing(pkg: String): SiblingSharing = when {
        same(pkg) -> SiblingSharing.Available
        !installed(pkg) -> SiblingSharing.NoSibling
        pinned(pkg) -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SiblingSharing.Available else SiblingSharing.NeedsAndroid12
        else -> SiblingSharing.NotPinned
    }

    /** True when any package of [uid] is [trusted]. */
    fun trustedUid(uid: Int): Boolean =
        (runCatching { pm.getPackagesForUid(uid) }.getOrNull() ?: emptyArray()).any(::trusted)

    /**
     * The SHA-256 digests of the certificates [pkg] is signed with, upper-case
     * hex without colons (the form `android:knownCerts` reads); empty when it
     * is not installed. A rotated key's past certificates are included.
     */
    fun digests(pkg: String): List<String> = certificates(pkg).map { sha256(it.toByteArray()).uppercase() }.distinct()

    /**
     * Warns, once per package and reason in this process, that the suite app
     * [pkg] was turned away ([why]), naming the certificates it presented:
     * what an owner adds to the pinned list when a key is missing. Only the
     * package and the digests are written.
     */
    internal fun refused(pkg: String, why: String) {
        if (!warned.add("$own>$pkg>$why")) return
        val presented = digests(pkg).joinToString(", ").ifEmpty { "no certificate (not installed)" }
        log.warning("aduki: suite app $pkg $why; it is signed with $presented, neither this app's key nor a certificate pinned in $META")
    }

    private fun same(pkg: String): Boolean =
        runCatching { pm.checkSignatures(pkg, own) == PackageManager.SIGNATURE_MATCH }.getOrDefault(false)

    private fun installed(pkg: String): Boolean = runCatching { pm.getPackageInfo(pkg, 0) != null }.getOrDefault(false)

    private fun pinned(pkg: String): Boolean =
        pins.isNotEmpty() && certificates(pkg).any { sha256(it.toByteArray()) in pins }

    /** The certificates [pkg] is signed with, past ones of a rotated key included. */
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun certificates(pkg: String): List<Signature> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val signing = info.signingInfo
            when {
                signing == null -> info.signatures?.toList().orEmpty()
                signing.hasMultipleSigners() -> signing.apkContentsSigners.toList()
                else -> signing.signingCertificateHistory.toList()
            }
        } else {
            // only for Android 8 and 9 before P; a package's own signatures, checked against the pins
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures?.toList().orEmpty()
        }
    }.getOrDefault(emptyList())

    companion object {
        /** The manifest meta-data that names the pinned certificates (a string array). */
        const val META = "pro.aduki.suite.CERTS"

        private val log: Logger = Logger.getLogger("pro.aduki")
        private val warned: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /**
         * The signing certificates of the installed package [packageName] as
         * SHA-256 digests in the `knownCerts` form (upper-case hex, no colons),
         * for a debug screen or a support script; empty when it is not installed.
         */
        fun describe(context: Context, packageName: String): List<String> = Signers(context, emptyList()).digests(packageName)

        /** Forgets which refusals were already logged (tests). */
        internal fun forgetWarnings() = warned.clear()

        /** The certificates pinned in [context]'s manifest ([META]), or none. */
        fun pinnedOf(context: Context): List<String> = runCatching {
            val info = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            val id = info.metaData?.getInt(META, 0) ?: 0
            if (id == 0) emptyList() else context.resources.getStringArray(id).toList()
        }.getOrDefault(emptyList())

        /** A SHA-256 digest as 64 lowercase hex characters, or null when [text] is not one. */
        internal fun digest(text: String): String? {
            val hex = text.trim().replace(":", "").lowercase()
            return hex.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        }

        internal fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Whether shared sign-in ("Continue as", a sibling's handoff code, sign-out
 * sync) can work between this app and its siblings on this device
 * ([Accounts.siblingSharing], [Signers.sharing]). An app hides "Continue as"
 * unless it is [Available], instead of offering a flow that never connects.
 */
enum class SiblingSharing {
    /**
     * A sibling is signed like this app, or, from Android 12, with a pinned
     * certificate. The sibling's own permission must also list this app's
     * certificate in its `knownCerts`, which this app cannot check.
     */
    Available,

    /**
     * A sibling is pinned but signed with another key, and this device runs
     * Android 8 to 11: the `knownSigner` permission does not exist there, so
     * the system refuses the bind.
     */
    NeedsAndroid12,

    /** A sibling is installed, signed with a certificate this app does not pin (`pro.aduki.suite.CERTS`). */
    NotPinned,

    /** No sibling is installed (or visible to this app). */
    NoSibling
}
