# What stapel keeps on the device, and whether it leaves in a backup

A device backup (iCloud, a computer, Google) and a device-to-device transfer copy an app's files to another
device. The rule for everything the SDK stores:

> **What names an account, holds unsent work or identifies the device is device-only by default. A plain
> preference may travel.**

## The table

| What | Android | iOS | In a backup |
|---|---|---|---|
| Session tokens (`stapel-session`) | an encrypted file in `noBackupFilesDir`, its key in the Keystore | a Keychain item, `AfterFirstUnlockThisDeviceOnly`, not synchronizable | no |
| "This sign-in was signed out of" (`stapel-session`): a salted fingerprint, no token and no account id; there only while a sign-out runs or could not be finished | `noBackupFilesDir/stapel-session` | `Application Support/stapel-session` | no |
| Sign-outs the server has not heard of (`stapel-session`): up to 4 records, each the refresh token of a session that has ended and its account id; until the server has answered, or 30 days after the sign-out when it was asked and did not answer. A device that is never online cannot ask: it keeps the record for 60 days at most, then the app deletes it unasked, the next time it runs | encrypted files `<namespace>.owed-<n>.vault` in `noBackupFilesDir`, a Keystore key each | Keychain items `<bundle id>.<namespace>.owed-<n>`, `AfterFirstUnlockThisDeviceOnly`, not synchronizable | no |
| Installation id (`stapel-session`) | `noBackupFilesDir/<namespace>.installation-id` | `Application Support/stapel-session` | no |
| Cached data, unsent messages (`stapel-cache-room`) | `noBackupFilesDir/stapel-cache` | `Application Support/stapel-cache` | no |
| Voice recordings not sent yet (`stapel-audio-platform`) | `noBackupFilesDir/stapel-audio` | `Application Support/stapel-audio` | no |
| Long recordings waiting to be uploaded, their owners and titles (`stapel-recorder`, in the store the app opens: `deviceOnlyStore(…, "recorder")`); the sound files lie where the app's `RecorderFiles` puts them: use `deviceOnlyDirectory` | `noBackupFilesDir/recorder` | `Application Support/recorder` | no |
| Undelivered analytics events, consent, anonymous id (`stapel-analytics`) | `noBackupFilesDir/stapel-analytics` | `Application Support/stapel-analytics` | no |
| Push: accounts, choices, what is registered, whether the token of a session that ended is still to be deleted, answers to offers (`stapel-push`) | `noBackupFilesDir/stapel-push` | `Application Support/stapel-push` | no |
| "Push was turned off or refused on a device of this app" (`stapel-push`) | `SharedPreferences` `stapel.push` | `NSUserDefaults` `stapel.push.turned_off` | **yes** |
| Downloaded audio, pictures | the cache directory | `Library/Caches` | no |
| Chosen language (`stapel-runtime`) | `SharedPreferences` `stapel.locale` | `NSUserDefaults` `stapel.locale.app` | **yes** |
| Which permission prompts were shown and answered (`stapel-permissions-platform`) | `SharedPreferences` `stapel.permissions` | `NSUserDefaults` `stapel.permissions.state` | **yes** |
| "This installation has run" (`stapel-session`) | — | `NSUserDefaults` `<bundle id>.<namespace>.installed`, and one for each `<namespace>.owed-<n>` | **yes** |

Not in the table: what a vendor SDK behind a provider artifact (Firebase, AppMetrica) keeps for itself; the desktop,
where a backup program copies the whole user directory and an app has no say; the browser, which has no device
backup (`localStorage`, IndexedDB and the origin-private file system belong to the origin on that machine). The
reference app writes a log to `Documents` when it is launched with `-stapelLogFile`; the argument is read in a release
build too, but only a developer tool can pass one.

### Why the four that travel may

- **Language**: a taste, with no account in it. On a new device it is the language the person chose.
- **Permission prompts**: kinds, dates and counts, no account. Whether a permission is granted always comes from the
  system. A refusal "for good" is known only from this memory on Android (on iOS only for location in the background),
  so on a restored device such a permission is offered through the system settings, not by a prompt.
- **Push turned off**: one boolean, no account. Set when a person turns push off, answers an `AskPolicy.AfterSignIn`
  offer or the system's prompt with no, or tells the push offer not to ask again; cleared when they turn push on.
- **The installed marker**: it says only that the Keychain item belongs to this installation. Restored to a new device
  there is no item: the person signs in. Restored to the same device after a reinstall it keeps them signed in. Absent
  (a first run, or an app new to the session module) it deletes an item a removed installation left.

## What a person sees on a new device

They sign in. Unsent messages and recordings stay on the old device.

Push, when it was turned off or refused on the old device: off for every account, with nothing asked and nothing
offered, until the person turns it on themselves. Otherwise it starts as on any new device. With
`AskPolicy.AfterSignIn` that means, for a person who never said no (or whose last choice was on, though another account
of the device was off):

- iOS: provisional authorization, so notifications arrive quietly without a question;
- Android 13 and newer: the app's explanation, then the system's prompt;
- Android where notifications are already granted (12 and older): ordinary, audible notifications without a question.

## An update from a build that kept these in the preferences

Once (push: at the first read of either push store; the installation id: when `sessionModule()` starts, or an id under
a namespace of the app's own when it is first asked for): the value is read, written to the device-only store, and then removed from the preferences. If the
process dies in between, the next start finds both, uses the new one and removes the old. If the copy cannot be written,
the old value is used and stays for the next start.

- **Push** (`NSUserDefaults` / `SharedPreferences` `stapel.push`): every choice moves (off per account, off for the
  installation, offers made and answered). The registration fingerprint is dropped, as it may be from another device's
  backup; the device registers its token again. An opt-out in it also sets the boolean that travels; an offer refused
  before the update does not. That adds no second row: the registry replaces the row of the same
  `device_id` and account.
- **Installation id** (iOS): moves unchanged. **A restore cannot be told from an update**: an old backup restored to a
  second device carries the first one's id, and both then share one registry row, so the device that reported last gets
  the pushes. That ends for a device when the app is deleted and installed again without a restore; backups made by
  this version no longer carry the id.

## The seam, for an app's own files

`stapel-runtime` has it, and the SDK's own modules use it. Call it from `androidMain` / `iosMain`:

```kotlin
// a directory: Android noBackupFilesDir/orders, iOS Application Support/orders marked as excluded
val dir = deviceOnlyDirectory(context, "orders")   // Android
val dir = deviceOnlyDirectory("orders")            // iOS

// a few small texts over it, each replaced whole
val store = deviceOnlyStore(platform, dispatchers, "orders")
store.write("draft", text)
```

On iOS the mark is on the directory and covers what is in it. It belongs to that directory, not to its name: one made
again has none, so ask the seam for the path at each start instead of creating it yourself. Names starting with `stapel`
are the SDK's and are rejected. The lint rule [`StapelRawDirectory`](lint.md#stapelrawdirectory) reports a persistent directory looked up
any other way.

## Android: leaving the preferences out too

The SDK's manifests set no backup attribute: what an app backs up is the app's decision. What the table marks "no"
needs nothing. To keep the preferences on the device as well, add to `<application>`:

```xml
android:dataExtractionRules="@xml/data_extraction_rules"
android:fullBackupContent="@xml/backup_rules"
```

The first is for Android 12 and newer, the second for older versions. The files:

```xml
<!-- res/xml/data_extraction_rules.xml -->
<data-extraction-rules>
    <cloud-backup><exclude domain="sharedpref" path="."/></cloud-backup>
    <device-transfer><exclude domain="sharedpref" path="."/></device-transfer>
</data-extraction-rules>
```

```xml
<!-- res/xml/backup_rules.xml -->
<full-backup-content><exclude domain="sharedpref" path="."/></full-backup-content>
```

`path="."` is every preference of the app, its own included; name `stapel.locale.xml` and `stapel.permissions.xml` to
leave out only the SDK's. `android:allowBackup="false"` does not replace these: on Android 12 and newer some
manufacturers' devices still transfer the app's data to a new device.

## What the platforms say

Read 2026-12-26.

- iOS backs up everything in the app's `Library` but `Caches`: "The contents of the `Library` directory (with the
  exception of the `Caches` subdirectory) are backed up by iTunes and iCloud"; `Documents`, `Application Support` and
  `Preferences` (where `NSUserDefaults` lives) are named as backed up, `tmp` as not
  ([File System Programming Guide](https://developer.apple.com/library/archive/documentation/FileManagement/Conceptual/FileSystemProgrammingGuide/FileSystemOverview/FileSystemOverview.html)).
- The mark on a directory covers its files: "To indicate the system can exclude a group of related files from iCloud
  Backup, move those files into a directory and update the directory's `isExcludedFromBackup` resource value." On a file
  it does not last: "Because certain file operations can reset resource values, make sure you set an excluded file's
  resource values each time you save it", so the SDK marks directories only. And it is no promise: it "exists only to
  provide guidance to the system about which files and directories it can exclude; it's not a mechanism to guarantee
  those items never appear in a backup or on a restored device"
  ([Optimizing Your App's Data for iCloud Backup](https://developer.apple.com/documentation/foundation/optimizing-your-app-s-data-for-icloud-backup)).
  A secret therefore belongs in the Keychain, not in an excluded directory.
- Keychain items `…ThisDeviceOnly` "*do not* migrate to a new device. Thus, after restoring from a backup of a different
  device, these items will not be present"
  ([kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly](https://developer.apple.com/documentation/security/ksecattraccessibleafterfirstunlockthisdeviceonly)).
- Android backs up shared preferences, `getFilesDir()`, `getDatabasePath()` and `getExternalFilesDir()` of every app
  targeting Android 6.0 (API 23) or higher unless it opts out (`allowBackup` defaults to `true`). "Files in directories
  returned by `getCacheDir()`, `getCodeCacheDir()`, or `getNoBackupFilesDir()` are always excluded even if you try to
  include them." Without a `<device-transfer>` section "that mode is fully enabled for all content except for
  `no-backup` and `cache` directories"
  ([Back up user data with Auto Backup](https://developer.android.com/identity/data/autobackup)).
