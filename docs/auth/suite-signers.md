# Checking differently signed apps

Play App Signing gives each suite app its own key, so a Play install of Mail, Calendar and Contacts is three apps with three different signatures. Shared sign-in between them rests on three things: each app's own `ACCOUNT_ACCESS` permission with the suite's certificates as `knownCerts`, the same certificates in `pro.aduki.suite.CERTS` (read by `Signers`), and Android 12 or later for the binding. See [Suite sign-in](suite.md#play-app-signing).

## What the unit tests cover

`android/src/test/.../signers.test.kt` and `broker.test.kt` (Robolectric, `./gradlew test -Paduki.android=true`) fail the build when `Signers` or `Callers` breaks in a mixed-signature setup:

- three apps with three keys admit each other only by their pinned certificates, and a sibling missing from the list is refused;
- a digest in any case, with or without colons, is read; a malformed one admits nobody;
- no pins, a missing `pro.aduki.suite.CERTS` entry, or an entry naming a missing array: same signature only;
- a package signed with several certificates is admitted when any of them is pinned;
- a pinned certificate never admits a package outside the suite's list;
- below Android 12 (API 26 and 30) a pinned sibling is trusted as a caller but not bound, and `Accounts.siblingSharing` says `NeedsAndroid12`;
- each app's broker permission name is its own (`SuiteBrokerService.permissionOf`).

What they cannot cover is the system's side: the package installer refusing a duplicate permission, and the `knownSigner` grant. That needs real installs.

## Checklist for a Play internal-testing build

Use two devices, or one device and an emulator with the Play Store: one on Android 12 or later, one on Android 8 to 11. Install from the internal-testing track, not with `adb install`, so that each app carries its Play signature.

**Signatures**

- [ ] `adb shell dumpsys package <package> | grep -A2 signatures`, or `Signers.describe(context, packageName)` on a debug screen, for each of the three apps. Each digest is in the suite's certificate array (`core_ui_suite_certs` in the suite) and in `docs/links.md`.
- [ ] The three digests differ from each other and from the upload key.

**Install order** (on each device, uninstall all three first)

- [ ] Mail, then Calendar, then Contacts: all three install, with no `INSTALL_FAILED_DUPLICATE_PERMISSION`.
- [ ] Contacts, then Calendar, then Mail: the same.
- [ ] After each order: `adb shell dumpsys package <package> | grep ACCOUNT_ACCESS` lists the three `…permission.ACCOUNT_ACCESS` names as requested. On Android 12 and later they are `granted=true`. Below Android 12 only the app's own one is granted.

**Android 12 and later**

- [ ] Sign in to Mail only. Open Calendar: "Continue as" offers the account, and choosing it opens Calendar without a password.
- [ ] The same from Calendar to Contacts and from Contacts to Mail, so that every app is a provider once and a caller once.
- [ ] Sign out of the device in one app ("Sign out of this device"): the other two sign out too.
- [ ] "Remove from this device" in one app: the account leaves the other two.
- [ ] `adb logcat | grep "aduki: suite app"` shows no refusal.

**Android 8 to 11**

- [ ] `Accounts.siblingSharing` is `NeedsAndroid12`, and no app offers "Continue as". Each app asks for the password.
- [ ] Sign-out in one app does not reach the others (expected: there is no channel there; see [Shared sign-in below Android 12](suite-below-12.md)).
- [ ] No crash, and no "Continue as" sheet that spins and then fails.

**Debug next to Play**

- [ ] A debug build of one app next to Play builds of the others is refused both ways (the debug key is not pinned on purpose), and the warning names the debug digest.

## A manual run without Play

Three local builds signed with three throwaway keys behave like Play installs:

1. Make three keystores (`keytool -genkeypair -keystore k1.jks -alias k -keyalg EC -validity 1`, and so on), never the real upload key.
2. Put the three SHA-256 digests (`keytool -list -v -keystore k1.jks`) in the suite's certificate array of a local build.
3. Build each app's release APK and sign it with its own keystore (`apksigner sign --ks k1.jks app-mail.apk`, `k2` for Calendar, `k3` for Contacts).
4. `adb install` them in both orders above and run the same checks.

Keep those keystores and the edited array out of the repository.
