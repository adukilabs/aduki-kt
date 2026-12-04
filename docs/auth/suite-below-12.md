# Shared sign-in below Android 12 (design note)

Status: **open**. Option 1 is done. Option 2 waits for a decision (adukilabs/aduki-kt#160).

## The problem

The broker (`SuiteBrokerService`) is protected by a `signature|knownSigner` permission. `knownSigner` exists from Android 12 (API 31). Below that, the system grants the permission only to an app with the same signature. Play App Signing gives each suite app its own key, so on Android 8 to 11 a Play-installed sibling can never bind to another app's broker. "Continue as", shared sign-in and sign-out sync cannot work there, and the suite supports API 26 and later.

Debug builds, and any set of apps signed with one key, are not affected.

## Option 1: say so (done)

`Accounts.siblingSharing(context, packages)` returns `NeedsAndroid12` on such a device, so the apps hide "Continue as" and ask for the password instead of starting a flow that never connects. See [Suite sign-in](suite.md#telling-whether-sharing-can-work). The suite apps still need to call it before they show the sheet.

What a person on Android 8 to 11 gets:

- each app signs in on its own (password, passkey or the Aduki ID browser sign-in);
- signing out in one app does not sign out the others;
- "Remove from this device" removes the shared `AccountManager` entry, but the other apps keep their own sessions until they next renew and find the entry gone.

## Option 2: a second channel without a shared signature

Two shapes, both reusing the handoff code Aduki ID already mints (`POST /v1/handoffs`, single use, bound to the receiver's DPoP key, 120 seconds):

**a. Through the browser session.** The app with no session opens Aduki ID's sign-in in a Custom Tab (the OIDC client the apps already have). If the browser still holds the id.aduki.pro session from an earlier sign-in, the person confirms with one tap and no password. No app talks to another app. This works only when the person signed in through the browser before, not after a native password sign-in.

**b. An intent with a short-lived code.** The caller starts an explicit activity in the signed-in sibling with its `jkt`. The sibling shows "Open Calendar as …?", mints a code for that key, and returns it in the activity result. The caller redeems it with its own key, as the broker path does. With no signature permission, the sibling must check who called (`getCallingPackage()` and `Signers.trusted`, which already work below Android 12 with pinned certificates). The code stays useless without the caller's key, so a stolen result gives nothing. It costs a new exported activity per app, a confirmation screen, and tests for a confused deputy.

Sign-out sync (a broadcast or a bind today) has no good equivalent in either shape. The renewal rules already end a session that Aduki ID ended (`auth.revoked`), so a device sign-out still reaches every app the next time it renews.

## Decision needed

Is the Android 8 to 11 share of the suite's installs large enough to build option 2?

- Data: Play Console, each app, Statistics or Android vitals, by Android version, after the 1.0.1 release has been out a few weeks.
- Until it is decided, option 1 stands: no shared sign-in on those versions, and no screen that offers it.

Record the decision here and on adukilabs/aduki-kt#160.
