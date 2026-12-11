# UI review

Two reviews are recorded here, newest first.

## Orientation review — after 1.2.22

The Android app is used upright on phones and sideways on handhelds. This review looked at the released 1.2.22 app on an Odin 2 Mini held in landscape (832 × 468 dp), then drew every screen at four shapes: a phone upright (393 × 852 dp), the Odin sideways, a Retroid Pocket 2S sideways (427 × 320 dp), and a tablet upright (850 × 1080 dp). Nothing in the app responded to orientation before this review.

### What was wrong sideways

| Area | Finding on the Odin | Result |
| --- | --- | --- |
| Navigation | The bottom bar and gesture strip took about a fifth of the height. | Sideways, the five tabs move to a rail down the left edge. Upright keeps the bottom bar. The rail scrolls, so every tab stays reachable on a 320 dp screen. |
| Sync | The status, mesh status and three counters filled the first screen. The device web was cut off and Active folders was two scrolls away. | Sideways, the status and Sync now sit in one row above two halves: the device web on the left, the counters and active folders on the right, each scrolling on its own. Four folders are visible without scrolling, and a live transfer shows at the top of them. This is the arrangement the desktop apps already use when wide. |
| Devices | The title and description pushed the device web off the screen. | Same two halves: web on the left, device list and Leave mesh on the right. |
| Folders | Two and a third folders were visible. | Two folders to a row sideways; six are visible. |
| Titles | Each tab opened with a 36 sp title above a line of description. | In a window under 600 dp tall, the title, description and action share one row. Under 600 dp wide the description is left out instead of being cut off after two words. |
| Chat | The title block took a fifth of the height before the first message. | One-line title and a slimmer message box when short. |
| Device web labels | "Last seen 12/3/26 10:59 PM" was wider than its label and wrapped, leaving "PM" on its own line. | The label gives the time if the device was seen today and the date otherwise. This is shared code, so SyncTosh and SyncDows show the same. |
| Conflict review | Two stacked versions above four stacked buttons need more height than a sideways screen has. The dialog kept the buttons and clipped the versions, so the choice had to be made without seeing them. | Sideways, the versions sit side by side and the buttons two to a row. In both orientations the details scroll if they still do not fit. |
| Storage warning | The same clipping with several destinations listed. | The text scrolls. |
| Pairing | The code to enter was below the fold. | Sideways, the code to show and the code to enter sit side by side. |

### Found in both orientations

| Area | Finding | Result |
| --- | --- | --- |
| Power & discovery | The chosen interval and window buttons were taller than the rest of their row, because the tick sat above the label. | The tick sits beside the label. |
| Sync counters | On a narrow screen "needs review" wrapped, making that card taller than the other two. | The three cards share one height. |
| Settings | A long description ran into the chevron. | The chevron keeps a gap. |
| File history | Its top bar was a different colour from every other screen's. | Matches the others. |
| Sync heading | Reported on the installed build: the heading flickered between "Sync in progress" and "Last synced …" while devices were syncing. A session was shown as in progress as soon as it was opened, before the other device had accepted it. A device that is busy with another peer declines, and this device retries every 0.15 to 5 seconds, so each attempt flashed the heading, the Sync now button and the peer's ring. | A sync is shown once the other device has answered, and only after it has lasted half a second, so declined attempts and syncs that find nothing to do are not shown at all. It clears the moment it ends. |
| Mac and Windows device web | Same cause in the desktop apps, found by reading the code after the Android report. A session was marked as syncing as soon as it was opened, so a device that declined because it was busy flashed its ring and the Sync now button. The status line was also set to "Scanning configured folders…" before the other device answered and was never reset after a decline, so it stayed on screen with nothing being scanned. | A device is marked as syncing, and the status line changes, only once the other device has answered. A declined attempt changes nothing on screen. |

### What was left alone

- Upright layouts are unchanged apart from the four small fixes above. On an upright tablet, Active folders stays below the device web, and the existing test for that still passes.
- An upright phone shows "Files are up to date" on two lines beside Sync now, and Active folders begins at the bottom edge of the first screen when the mesh has five or more devices. Both follow from the approved order of the Sync screen.
- Settings and the secondary screens (Power & discovery, Cloud sync, File history, Wi-Fi rules, the folder picker, File filters) stay a single scrolling column sideways. They were drawn at the Odin's size and nothing is clipped.

### Verification

| Target | Result | What ran |
| --- | --- | --- |
| Android | 142 passed | Existing tests plus `OrientationLayoutTest` (8), `LastSeenLabelTest` (3) and `SyncIndicatorTest` (3). |
| macOS app | 91 passed | Existing tests; the device web label is shared. `StableSessionTest` now also asserts that a session the other device declines is never announced, and one it takes up is announced once. |
| Windows app | 89 passed | As macOS. |

`OrientationLayoutTest` draws all five tabs at the phone, Odin and Retroid sizes, the Sync tab on an upright tablet and during a transfer, the conflict dialog in both orientations, and six secondary screens sideways. It asserts where the tabs are, that the device web, Sync now, Active folders, the first folder and a live transfer are on the Odin's first screen, that folders sit beside the web sideways and below it upright, and that both conflict versions and all four choices are displayed. Pictures are written to `apps/android/app/build/ui-review/`.

The heading flicker was not reproduced: a four-minute watch of the Odin syncing with one Mac, sampled about three times a second, showed a steady heading, because it takes a second device keeping the Mac busy. The cause was traced in the code, and `SyncIndicatorTest` covers the half-second rule; the Android change to when a sync is announced has no automated test. On the desktop apps the session-level rule is tested, but the runtime code that turns it into the ring and status line is not, and the flash was not observed in a running Mac or Windows app.

**Not verified on a device.** These layouts were drawn by Robolectric at the Odin's dimensions, not run on the Odin. Release builds are signed in CI, so a local build cannot replace the installed app. Still to check on hardware: the rail beside a display cutout or three-button navigation, the on-screen keyboard over Chat and the pairing code sideways, and how a dialog is positioned (Robolectric does not place dialogs the way a device does, so the conflict dialog's content was checked but not its position).

## 1.2.16 testing candidate

Reviewed Android (SyncDroid-Mesh), Windows (SyncDows), and macOS (SyncTosh). Linux currently has a planning document rather than an implemented app. This review covers the current source, not previously published installers.

### Changes made

| Area | Finding | Result |
| --- | --- | --- |
| Desktop pairing | Pasting a complete code into the individual digit boxes lost digits; keyboard submission was awkward. | One labeled input accepts a complete code, spaces from copied codes, edits, and Enter. Incomplete codes, lockout, and busy state prevent submission. |
| Android pairing | Clearing the native input could leave the previous code in Compose state. Repeated taps could start concurrent joins. A discovery timeout could leave a searching status. | Input listeners read current state, one join runs at a time, Back cancels that attempt, and discovery timeout gives a retry instruction. |
| Pairing expiry | Expired codes remained visible or had a fixed lifetime label. | Codes have a live expiry indicator and disappear when expired, with instructions to generate a replacement. |
| First run | The Sync screen did not offer an obvious setup action. Desktop folder creation allowed entry before the required mesh existed. | Setup actions are on Sync. Desktop Add is disabled until a mesh exists, with an explanation in the empty state. Android offers Pair a device when there are no peers. |
| Desktop layout | At 420 dp and 150% text size, the Sync heading could collapse to zero width. | Heading and wrapping actions occupy separate rows. Several form dialogs now scroll. |
| macOS mesh diagram | Names could clip inside a fixed circle; online peers showed only initials. | Uses the measured diagram layout already in SyncDows, with separate full names and status labels. A layout test covers 0–64 peers, narrow windows, and enlarged labels. |
| Android navigation | System Back did not navigate secondary screens or traverse the folder picker. | Back returns through settings and folders, clears file selection before leaving, and cancels pairing. Folder removal prevents navigation while running. |
| Desktop device management | Removal was hidden behind right-click. | Each peer has an accessible options button. Removal still requires confirmation; Cancel leaves the device untouched. |
| Desktop status and settings | A saved mesh was described as online without any nearby peer. About appeared clickable without an action. macOS referred to a notification bar. | Status distinguishes setup, waiting, and nearby peers; About is static information; macOS says menu bar. |

### Verification

| Target | Result | What ran |
| --- | --- | --- |
| Android | 120 passed; debug APK built | Existing unit tests and 3 new Compose/Robolectric UI regressions on simulated API 35, using native graphics. |
| Windows app | 83 passed | Existing tests plus 11 Compose UI tests under Xvfb on Linux. |
| macOS app | 85 passed | Existing tests plus 12 Compose UI tests and the mesh-layout regression under Xvfb on Linux. |
| Shared protocol/core | 85 passed; 1 skipped | Protocol and sync-core tests. The optional release-network smoke test was skipped. |
| macOS updater | 6 passed | Python installer/update tests. |
| Windows installer | Passed on native Windows CI | Legacy per-user MSI guard; fresh Program Files installation; machine-wide MSI registration; scripted uninstall; mesh-data retention. [Run](https://github.com/Fullm3t41/SyncDroid-Mesh/actions/runs/37414581998). |

The desktop interaction tests cover pasted/cleared pairing codes, Enter, incomplete input, lockout, duplicate submission, expired offers, both first-run actions, folder setup gating, device removal and cancellation, chat send/clear, appearance, and settings actions. UI callback tests establish that the correct action is invoked; they do not establish delivery to another device.

Desktop rendering covers Sync, Folders, Devices, Chat, Settings, Cloud sync, Background operation, Power & discovery, and File history in light and dark themes. Narrow-window checks use 420 dp with 150% text size. Android regressions cover clearing the native code input, disabling input while joining, and traversing a child folder with system Back. Android rendering was inspected for pairing in both themes and a nested folder picker.

Screenshots are generated by the tests in:

- `apps/windows/build/ui-review/`
- `apps/macos/build/ui-review/`
- `apps/android/app/build/ui-review/`

Cross-platform CI now uploads these screenshots and test reports. The [cross-platform checks](https://github.com/Fullm3t41/SyncDroid-Mesh/actions/runs/37413116948) subsequently passed on native Windows and macOS runners and the Android build runner.

To reproduce, run `./gradlew --no-daemon test` in each desktop project and `./gradlew --no-daemon testDebugUnitTest assembleDebug` in `apps/android`. On Windows, use `gradlew.bat`. Desktop UI tests on a headless Linux host need a display, for example `xvfb-run -a ./gradlew --no-daemon test`. Android's first Robolectric run downloads its Android runtime; a restricted cloud host must pass its proxy/trust-store configuration to the test JVM and allow the Maven repository.

### Remaining verification and product gaps

- **Further native OS behavior is pending:** upgrades from real older installations, file pickers, touch keyboard, firewall prompts, tray/menu-bar behavior, launch at login, macOS permissions, and signed updates. Windows CI verified fresh installation, uninstall and data retention on a disposable runner; a new-PC test still needs to confirm the user's reported installation scenario.
- **Real multi-device workflows are pending:** pairing and approval, discovery on Wi-Fi, file transfer, chat delivery/attachments, offline recovery, conflict resolution, and reconnection. Existing automated tests cover parts of these systems; they do not replace a Windows–macOS–Android device run.
- **Cloud sign-in is pending:** Google Drive and OneDrive need configured release credentials and real accounts/devices. Scope and account controls were rendered; OAuth and remote transfer were not exercised.
- **Android live-device behavior is pending:** permissions, keyboard visibility, background service, storage providers, and gesture navigation. An API 36 emulator without hardware acceleration eventually booted but showed system-service hangs and timed out during installation. It did not produce a successful live-app check. Robolectric checks are reported separately above.
- **macOS feature gaps remain:** SyncTosh does not currently expose Windows' Leave mesh or global overwrite-only exception settings. These require runtime/store work beyond the UI fixes made here; the review does not imply feature parity.

The passing checks support the specific flows above. They are not a certification that every function works on a fresh native installation. The Windows install log from the reported new-PC failure is still needed to identify that particular failure.
