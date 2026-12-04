# Suite sign-in and the Accounts Center

Since 0.8.0 the apps of one publisher (the Aduki suite) share **who is signed in**, never a token:

- the **device directory** (`AccountDirectory`): one `AccountManager` entry per account on the device, with its profile, and no secret;
- **per-app sessions**: each app has its own DPoP key and its own refresh token, and only that app rotates it;
- the **broker** (`SuiteBroker`, `SuiteBrokerService`): an app with no session of an account asks a signed-in sibling **on demand** for a single-use code bound to its own key, then redeems it with that key;
- the **Accounts Center** (`AccountsCenter`): add, switch, sign out, remove from the device, unlink.

It needs Aduki ID with handoff `jkt`/`expires_in`, device groups, `GET /v1/me`, link tickets, the rich `GET /v1/center` and DPoP nonces (live since 2026-11-04).

## Renewal rules

The SDK drops tokens only when Aduki ID says the session is over:

| Answer to `POST /v1/tokens` | Exception | Tokens |
| --- | --- | --- |
| `401 auth.reused`, `auth.revoked`, `auth.expired`, `auth.invalid` | `AdukiException.Unauthorized`, `ended == true` | dropped |
| `401 auth.dpop` | `AdukiException.Proof` | kept |
| `401 auth.nonce` (after the one retry) | `AdukiException.Proof` | kept |
| `401 auth.factor`, `auth.stale` | `AdukiException.Unauthorized`, `ended == false` | kept |
| `5xx`, `503 auth.unavailable`, network | `AdukiException.Network` / `IOException` | kept |

More guarantees:

- **DPoP nonce.** Every answer to a DPoP request carries `DPoP-Nonce`; the `Dpop` interceptor keeps it per origin (shared by every `Dpop` of the process) and puts it in the next proofs. A phone with a wrong clock is therefore not refused. On `401 auth.nonce` (or OAuth `400 use_dpop_nonce`) the request is sent once more with the nonce. No other failure is retried, so a refresh refused as reused is never sent twice.
- **Synchronous saves.** Rotated tokens go to `TokenStore.saveNow` (new; it defaults to `save`) before they are used. `Accounts.save` (`Mode.Own`) writes with `commit()`. A store backed by `SharedPreferences` must not `apply()` a rotated refresh token.
- **One rotation per session in a process.** Renewals are serialised by a process-wide lock per Aduki ID session, across `Aduki` instances: a sign-in client and a redeem client sharing one `TokenStore` rotate once.
- **The key is read lazily.** `Aduki.Builder.dpop { AndroidKey.open() }` reads the key when the first proof is signed and again while that fails, instead of once at build.

## Device directory

```kotlin
val directory = AccountDirectory(context, packages = SUITE)   // SUITE: the three package names
directory.upsert(aduki.account()!!)                            // after any sign-in: GET /v1/me
directory.list()                                               // personal first, then by tenant name
directory.changes()                                            // Flow, also fed by other apps' entries
```

Entries keep the handle as the account name (shown in Settings > Accounts). The user data is at version 2:

| Field | Content |
| --- | --- |
| identity | `v=2`, the real `hex`, `handle`, `name` |
| kind and tenant | `kind`, tenant `hex`, `tenantName`, `role` and `owner` |
| profile | `photo` (the tag from `/v1/me`), `center`, `unlock`, `links` |
| this device | `group` (the account's device group here) |
| link state | `linked`, `removedBy` (the tenant's name) and `refusal` (why it is not linked) |

Each app also keeps a private mirror. When entries vanish (the system purges them when the app owning the authenticator is uninstalled), use `orphans()` to list them, check with Aduki ID, then call `restore(hex)` or `forget(hex)`. An entry missing on its own does not mean the account signed out.

`reconcile(view, current)` merges `GET /v1/center` and never drops an account. Accounts in the center become linked. Accounts it no longer lists are kept as device-only (`linked = false`, `refusal = Unlinked`), with `removedBy` set to the tenant's name when a tenant removed a member.

### Migrating email-keyed entries

Suites before 0.8.0 wrote entries with `hex` set to the email. With a live session, call:

```kotlin
directory.migrate(aduki.account()!!)?.let { (email, hex) ->
    // re-key what the app stores per account: the active account, contacts.phonebook, ...
}
```

The entry is updated in place, so no app signs out. This app's `Mode.Own` tokens under the email move to the hex (`Accounts.rekey` does the same on its own). `needsMigration()` tells whether an old entry is still there. The old marks `own.*`, `suite.session.*` and `handoff.*` are left for older siblings.

## Broker

Provider side: subclass once and declare it in the manifest.

```kotlin
class Broker : SuiteBrokerService() {
    override val packages = SUITE
    override suspend fun hasSession(hex: String) = sessions.client(hex) != null
    override suspend fun handoff(hex: String, target: String, jkt: String) =
        sessions.client(hex)?.handoff(target, Handoff.BROKER_TTL, jkt)   // ttl 120, bound to the caller's key
    override suspend fun signedOut(group: String) { /* end this app's session of that group */ }
    override suspend fun activate(hex: String) { /* "use in all apps": switch on resume */ }
    override suspend fun removed(hex: String) { /* 0.8.1: end this app's own session of hex, forget it */ }
}
```

When an account leaves the device (`AccountsCenter.removeFromDevice`, `signOutDevice`), the siblings are told before its entry goes, and each is waited for: `signedOut(group)`, then `removed(hex)` (0.8.1). `removed` also reaches a sibling whose session of the account is in another device group (it signed in with a password). `SuiteBroker.removed(hex)` returns the siblings that confirmed; a sibling on 0.8.0 does not know the call and is left out, so the app may tell it another way.

Each app declares **its own** permission, `<its package>.permission.ACCOUNT_ACCESS`, protects its broker with it, and requests every sibling's:

```xml
<permission android:name="${applicationId}.permission.ACCOUNT_ACCESS"
    android:protectionLevel="signature|knownSigner" android:knownCerts="@array/suite_certs"
    tools:targetApi="s" />
<uses-permission android:name="pro.aduki.mail.permission.ACCOUNT_ACCESS" />
<uses-permission android:name="pro.aduki.calendar.permission.ACCOUNT_ACCESS" />
<uses-permission android:name="pro.aduki.contacts.permission.ACCOUNT_ACCESS" />
<queries>
    <intent><action android:name="pro.aduki.action.ACCOUNT_BROKER" /></intent>
</queries>

<application>
    <meta-data android:name="pro.aduki.suite.CERTS" android:resource="@array/suite_certs" />
    <service android:name=".Broker" android:exported="true"
        android:permission="${applicationId}.permission.ACCOUNT_ACCESS">
        <intent-filter><action android:name="pro.aduki.action.ACCOUNT_BROKER" /></intent-filter>
    </service>
</application>
```

- **A permission name is unique per package.** Android lets only one package declare a name, whatever its certificate: a second app declaring the same one fails to install with `INSTALL_FAILED_DUPLICATE_PERMISSION`. Earlier versions of these docs named one shared `pro.aduki.permission.ACCOUNT_ACCESS`; with it, only the first suite app installed stayed (adukilabs/suite#346). `SuiteBrokerService.PERMISSION` is deprecated.
- **Install order does not matter.** A permission declared by an app installed later is granted to the apps already installed that request it, so a `<uses-permission>` for a sibling that is not installed yet is harmless.
- `SuiteBrokerService.permissionOf(packageName)` returns `"$packageName.permission.ACCOUNT_ACCESS"`, for code that needs the name (a `sendBroadcast` receiver permission, a check), instead of building the string by hand.

Every call goes through `Callers`. The calling uid must belong to a package in `packages`, and it must be signed like this app (`SIGNATURE_MATCH`) or with a certificate pinned in `pro.aduki.suite.CERTS` (1.0.3, `Signers`). There is no debug bypass: a debug-signed APK next to a Play-signed one is refused.

### Play App Signing

Play gives each app its own signing key, so Play installs of the suite never match each other's signature. Each app lists the suite's Play certificates (SHA-256) in a string array, used twice: as the `knownCerts` of `ACCOUNT_ACCESS` (Android 12 and later grant the permission to those signers), and as `pro.aduki.suite.CERTS`, which `Signers` reads for callers and for `SuiteBroker.installed()`. Below Android 12 the system grants the permission only to the same signature, so pinned siblings are trusted as callers but cannot be bound there.

Below Android 12 there is therefore no shared sign-in between apps with different keys: see [Shared sign-in below Android 12](suite-below-12.md).

A digest is hex, any case, with or without colons. Listing an extra certificate admits nobody, because only its key holder can sign with it, so keep every value Play shows for an app rather than guessing which one devices receive.

**Reading the digests of an install:**

- `Signers.describe(context, packageName)` returns the installed package's digests in the `knownCerts` form (upper-case hex, no colons), for a debug screen or a support script.
- `adb shell dumpsys package <package> | grep -A2 signatures` on a device.
- Play Console › the app › Test and release › App integrity › App signing shows the app signing key. App bundle explorer › a version › Downloads › Signed, universal APK, then `apksigner verify --print-certs`, shows the exact certificate Play serves.

**A wrong or stale list is logged, not silent.** When a sibling is refused, the SDK writes one warning per package and reason to the `pro.aduki` logger (`java.util.logging`), naming the package and the certificates it presented, and nothing else:

```
aduki: suite app pro.aduki.contacts was refused as a broker caller; it is signed with B3D184D7…, neither this app's key nor a certificate pinned in pro.aduki.suite.CERTS
```

It is written when `Callers` refuses a suite package, when `installed()` skips an installed sibling it does not trust, and when `bindService` throws `SecurityException` (the sibling's `knownCerts` do not list this app). Add the named digest to the list of the app that refused.

To check a build where the apps are signed with different keys (a Play internal-testing release), follow [Checking differently signed apps](suite-signers.md).

Caller side:

```kotlin
val broker = SuiteBroker(context, SUITE)
when (val pull = broker.open(hex, key) { code -> Aduki.exchange(code, dpop = key, tokenStore = store, device = label).client }) {
    is SuiteBroker.Pull.Opened -> use(pull.value)
    is SuiteBroker.Pull.NeedsPassword -> askPassword(hex, pull.reason)   // NoSibling, SignedOut, Offline, Refused
}
```

`open` tries each installed sibling that is signed like this app. A sibling that holds no session, or a code that turns out spent, moves on to the next sibling. After a network failure the whole round is tried once more after a short pause. Only then does it return `NeedsPassword` with the reason. `providers(hex)` pings the siblings first, so a "Continue as" sheet can decide its primary button before the person taps.

This SDK no longer pushes codes to siblings (the old `Accounts.offer`/`claim` path is removed). An older sibling (0.7.x) may still leave one in the account entry for this app: call `pending(hex)`, redeem it, then `settle(hex, code)`. The code is deleted only after it was redeemed or refused, and its expiry is left to Aduki ID.

### Telling whether sharing can work

`Accounts.siblingSharing(context, SUITE)` says whether "Continue as", a sibling's handoff code and sign-out sync can work on this device. It reads the package manager only (no bind, no network), so it is cheap enough to call on resume:

| `SiblingSharing` | Meaning | The app |
| --- | --- | --- |
| `Available` | A sibling is signed like this app, or with a pinned certificate on Android 12 and later | offers "Continue as" (`SuiteBroker.providers` still decides which accounts) |
| `NeedsAndroid12` | Siblings are pinned but signed with other keys, and the device runs Android 8 to 11 | hides "Continue as", asks for the password |
| `NotPinned` | A sibling is installed, but its certificate is not in `pro.aduki.suite.CERTS` | hides it; the warning on the `pro.aduki` logger names the missing digest |
| `NoSibling` | No other suite app is installed (or visible: `<queries>`) | hides it |

With several siblings, the best case wins: one `Available` sibling is enough. `Signers(context).sharing(packageName)` gives the same answer for one sibling. `Available` covers this app's side only: the sibling's own permission must also list this app's certificate in its `knownCerts`, which this app cannot read.

## Accounts Center

```kotlin
val center = AccountsCenter(context, directory, sessions, broker)   // sessions: this app's client per account
center.accounts                                     // StateFlow<List<CenterAccount>>; center.watch(scope) follows other apps
center.refresh()                                    // GET /v1/me + GET /v1/center, merged (never drops)

// Add: sign the other account in here with link = true, then link it to the active one.
val opened = Aduki.signIn(handle, password, code, dpop = key, tokenStore = storeFor(handle), link = true)
when (val added = center.add(activeClient, opened)) {
    is AccountsCenter.AddResult.Linked -> …
    is AccountsCenter.AddResult.DeviceOnly -> show(added.reason)   // TenantDenies (403), SecondPersonal (409), NotAsked, Failed
}

center.switch(hex)                   // this app only; switch(hex, allApps = true) asks the siblings too
center.signOut(hex)                  // this app's session of hex; the row stays
center.removeFromDevice(hex)         // its device group ends; the entry goes for every app; stays linked
center.unlink(hex, code)             // DELETE /v1/links (fresh TOTP); stays on the device, device-only
center.signOutDevice(hex)            // every app on this device for hex; signOutDevice() for every account
center.profile(hex)                  // GET /v1/me, stored in the directory
```

On the client:

| Call | Does |
| --- | --- |
| `Aduki.account()` | `GET /v1/me`, cached |
| `center()` | `GET /v1/center`; `center` is null for a lone account |
| `link(ticket)` | `POST /v1/links {ticket}` |
| `unlink(code)` | `DELETE /v1/links` |
| `endDevice()` | `DELETE /v1/sessions?group=`, then forgets the tokens |
| `removeFromDevice(account, group)` | `DELETE /v1/sessions?group=&account=` |
| `handoff(target, ttl, jkt)` | `POST /v1/handoffs`, bound to the receiver's key |

`Aduki.signIn` and `Aduki.exchange` return `Opened(client, group, ticket)`.

`SwitcherState`, `Linked`, `Switcher`, `Center.fetch`, `Accounts.reconcile`, `Accounts.refresh` and the push handoff calls (`offer`, `claim`, `offered`, `withdraw`, `holds`) were removed in 0.8.0. Use `AccountsCenter.accounts` for the rows, `AccountDirectory` for the entries and `SuiteBroker.open` for a sibling's session; see the CHANGELOG.
