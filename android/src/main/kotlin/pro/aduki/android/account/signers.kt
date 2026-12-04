package pro.aduki.android.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.security.MessageDigest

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
 *    <meta-data android:name="pro.aduki.suite.CERTS" android:resource="@array/aduki_suite_certs" />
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

    /** True when any package of [uid] is [trusted]. */
    fun trustedUid(uid: Int): Boolean =
        (runCatching { pm.getPackagesForUid(uid) }.getOrNull() ?: emptyArray()).any(::trusted)

    private fun same(pkg: String): Boolean =
        runCatching { pm.checkSignatures(pkg, own) == PackageManager.SIGNATURE_MATCH }.getOrDefault(false)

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
