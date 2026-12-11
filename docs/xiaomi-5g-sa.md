# Xiaomi 12 (cupid) and Telekom 5G+ standalone

This fork adds root support for Xiaomi phones with a Qualcomm modem. It was written for the **Xiaomi 12 ("cupid", Snapdragon 8 Gen 1) on Telekom Deutschland**, where the goal is 5G standalone (SA), which Telekom brands "5G+".

**Status: untested on a real Xiaomi 12 and on a Telekom SIM.** What was run is listed under [Verification status](#verification-status). Treat the first run on your phone as a field test, and use the [checklist](#field-test-checklist) so the result is useful.

## Read this first

1. **The app can open the phone's side of 5G SA. It cannot open Telekom's side.** For SA to work, the phone's carrier settings, allowed network types, IMS and modem must all allow it, and the network must put the phone on SA. This app only changes the Android-side settings, and it tells you which side is holding things back.
2. **Telekom does not describe SA as an always-on feature for every phone.** This is what Telekom's own pages said when they were read on 2026-12-10 ([the 5G+ Ultra option page](https://www.telekom.de/shop/optionen/mobilfunk-optionen/5g-plus-ultra) and [the April 2026 press release](https://www.telekom.com/de/newsroom/aktuelles/medieninformationen/2026/04/telekom-bietet-5g-fuer-noch-stabilere-videocalls-unterwegs)):
   - Its standalone 5G ("5G+") is sold as the free **5G+ Ultra** option, which needs a current MagentaMobil tariff (booked from August 2024).
   - The phone must be on Telekom's supported list: iPhone 15 to 17, Google Pixel 11, Samsung Galaxy S24 to S26 (without FE), Galaxy Z Fold7, all Xiaomi 15 and all Xiaomi 17 models. **The Xiaomi 12 is not named.**
   - As the page describes it, the option switches on by itself when a 5G+ Ultra application starts: gaming with NVIDIA GeForce NOW or Sora Stream, or FaceTime video calls on iPhone.
   - The pages say nothing about plain SA for all customers, and nothing about VoNR. A web search also quoted an earlier Telekom page for the 5G+ Gaming option, which no longer loads. It said SA is used while the application runs and the connection then returns to 5G NSA.
   - teltarif reported on 2025-03-11 ([article](https://www.teltarif.de/telekom-5gsa-samsung-galaxys25/news/98064.html)) that Telekom's standalone 5G then ran only through a booked **5G+ Gaming** option, first on the Samsung Galaxy S24 Ultra and later the S25 series, that a phone barely registered on SA fell back to LTE with the 5G extension, and that it was "not usable in practice". A web search also returned a summary of Telekom's price list of options (dated 2026-10-01) that gives 5G+ Ultra access to the standalone network with a current MagentaMobil tariff, a phone that supports 5G+ and a partner app; that list was not opened directly. Both fit the pages above: the gate is a booked option plus a list of phones.
   - **Network slicing** is part of what Telekom sells as 5G+ Ultra and exists only on standalone 5G. A phone has no setting that asks for a slice: the network assigns it. The one slice setting in the carrier configuration, `show_5g_slice_icon_bool`, only decides whether an icon is shown (it reads true on the Xiaomi 12).
   - These pages change, so check Telekom's current ones.
3. **Even a perfect phone-side setup may therefore leave a Xiaomi 12 on 5G NSA.** If the app reports that every phone-side setting is open and the phone is still on NSA, the remaining gates are Telekom's device list, the modem's carrier profile (see [what this app cannot do](#what-this-app-cannot-do)) and coverage. That result is still useful: it tells you the phone is not what is in the way.

## What changes on a Xiaomi or Qualcomm phone

| Area | Tensor Pixel (unchanged) | Xiaomi / Qualcomm phone |
| --- | --- | --- |
| Device detection | Codename list of Pixel 6 to 10 | Brand Xiaomi, Redmi or POCO plus a Qualcomm SoC or `qcom` hardware. The Xiaomi 12 shows as "Xiaomi 12 (cupid)" |
| Fix 5G | Reads the modem's 5G capability profile and installs the modem patches the phone needs | Applies the Android-side settings only (below), then reads whether the phone is on SA |
| Modem patches (`cfg.db`, UE capability table) | Offered | **Hidden and never offered.** They are Tensor files that do not exist on a Qualcomm phone |
| Setup checks | Includes a "Modem region patch" check | The patch check is dropped, and a non-blocking "Settings after a restart" check is added on Xiaomi |
| Samsung OEM RIL node for LTE+ CA | Used | Not queried on a known Qualcomm or MediaTek modem |
| Field-test report | As before | Adds the device family and a "STANDALONE 5G" section with the SA verdict |
| Root write allow-list | Six `persist.*` properties | **Unchanged.** No Qualcomm or Xiaomi property names were added |

### What Fix 5G writes on this phone

With root, on one SIM:

- Carrier configuration overrides: VoLTE available, enhanced 4G LTE editable and on by default, LTE+ icon shown, VoNR enabled and its setting visible (Android 14 and later), and 5G availability set to NSA **and** SA.
- Allowed network types: if the **User** or **Carrier** reason leaves out 5G or 4G, both are added back. If they already allow both, your own preference is kept.
- An IMS re-registration.

Fix 5G first saves the User and Carrier network-type masks, the 5G availability setting and the bands. **Undo** (Home → Controls) restores those. It does not switch VoLTE or VoNR off again. If a change removes service, the power icon in the app restores all app-managed SIM settings and reboots. Nothing is written to the modem.

### Re-attach and the SA check

- **Check SA now** re-reads the live state and gives one of these answers: connected to SA, on 5G NSA, no service, the phone is blocking SA (Fix 5G can open it), the phone side is open but the phone is not on SA, or state unknown. Data on NR means SA. Data on LTE with an NR secondary cell means NSA.
- **Re-attach (airplane mode, 10 s)** switches airplane mode on for ten seconds and off again so the modem registers with the new settings. Calls and data stop for that time. With root, the app turns airplane mode off again if the change fails half way. With Shizuku, the cycle runs in a shell of its own, so it finishes even if HyperOS ends the app, and the app reads the airplane-mode setting to confirm it happened.
- **Restart modem** restarts the modem through Android's own telephony service (`ITelephony.rebootModem`, the call behind `cmd phone restart-modem`, which a ROM built as "user" refuses at the shell but not at the service). The modem starts again and chooses its carrier profile for the SIM from scratch. Calls and data are down for about half a minute, an emergency call too. It is a harder re-attach, not a way to write to the modem: nothing is written. It needs root or Shizuku and a phone that is not a Tensor Pixel; the phone may refuse it, and the app then says so. It has not been run on a phone.
- For Telekom SIMs (26201, 26206) the report adds a note about how Telekom provides SA.

### Test standalone 5G (about 1 minute)

This button is on the Fix 5G card on a phone that is not a Tensor Pixel, when a Shizuku shell is available. It exists for one case: the phone is on 5G NSA, every Android-side setting is open, and it never gets SA. It answers whether the phone and its modem can register on SA at all, or whether they never try.

It asks for the **Phone permission** first, because it has to read what the phone is registered on while it runs. Without that permission it does not start and changes nothing.

What it does, in order:

1. Reads the network-type setting of this SIM (`cmd phone get-allowed-network-types-for-users`) and refuses to go on if it cannot read it exactly, if 5G is not allowed (run Fix 5G first) or if it is already 5G only.
2. Saves that setting in the app, then starts a **restore timer** in a shell of its own. The timer needs nothing from the app: if the app is closed or killed in the middle, the setting is put back anyway.
3. Sets this SIM to **5G only** (`set-allowed-network-types-for-users`) and reads it back. On a 5G-only setting a phone that can use standalone 5G here registers on it; one that cannot has no service until the test ends.
4. Watches the data technology every 2 seconds for the test's length (60 seconds). SA counts as having worked when two readings in a row are in service on NR. Each reading also records the packet-data registration state (searching, denied, registered), **the network's refusal reason** where Android reports one (a 3GPP reject cause such as #7, #11 or #27, shown with its meaning) and how many 5G cells the modem lists.
5. Reads the 5G lines of the radio log, then puts the setting back and reads it back, trying up to four times, and cancels the timer only once the setting is confirmed.
6. Keeps the result, so **Copy diagnostics** carries it in a section "Last standalone 5G test" (the screen shows it only once).

The answer:

- **Standalone 5G worked.** The phone, the modem and Telekom let this SIM onto SA, at least while 5G was the only choice. That shows SA is possible, not that the modem will pick it under your normal setting, where it may still prefer NSA. Note whether a 5G+ Ultra application was running during the test: it decides whether Telekom's option was needed.
- **No standalone 5G.** The app says what the readings add up to:
  - *A refusal reason from the network:* the network answered the phone's 5G registration with a refusal. That is the network's decision about this SIM on this phone and no setting on the phone can overrule it. On Telekom the report adds the note about the option and the phone list. This is the most useful answer the test can give.
  - *No 5G cells at any reading:* either there is no standalone 5G where you are, or the modem is not scanning for it. Try outdoors and run it again.
  - *5G cells listed but no registration and no refusal:* the cells may only anchor 4G, or the refusal was not passed on. The radio-log lines (below) may say more.
  - *Nothing beyond "no service":* the app lists the 5G lines the modem logged during the test. With no such lines at all, the modem very probably never tried, which means standalone 5G is switched off in its carrier profile for this SIM, a modem-side limit this app cannot change.
- **The test shows nothing either way.** The phone gave no answer about what it was registered on at any reading (usually the Phone permission), so nothing can be said about SA. The setting is still put back. Allow the permission and run it again.
- **Not run**, with the reason, when it could not read or write the setting safely, or when an earlier test had not finished.

If a restore cannot be confirmed, the app keeps its note, shows a red **Restore my network setting** button and says so. To put it back by hand: Settings, SIM cards & mobile networks, your SIM, Preferred network type, then the 5G/4G/3G/2G (automatic) entry. Do not start the test if you may need to call in the next few minutes: while SA is unavailable the phone has no service for up to a minute.

## Install

The release APKs linked at the top of the README are built from the upstream project and **do not contain these changes**. Build this branch (see [building](building.md)), or take the APKs from this repository's CI run, if Actions are enabled on your fork. The CI workflow uploads them as build artifacts.

- The **debug** APK is signed with a debug key and installs as `com.nirmala.pixel5gims.preview`, so it sits next to the upstream app and does not need it removed. Grant this package its own Superuser access in Magisk, KernelSU or APatch.
- The **release** APK is unsigned and cannot be installed until you sign it.

## Use it

1. Open the app and choose **Root** (approve Superuser) or **Shizuku** (start it first and allow this app). Shizuku is enough for the carrier settings. If your Shizuku server runs as root, which Magisk and KernelSU users get when they start it from a root shell, Copy diagnostics and the shell route below also run as root. If Root mode will not start, see [Root mode says it cannot create a shell](#root-mode-says-it-cannot-create-a-shell).
2. On Home, check the **This phone** tile names your phone, then open **Setup** and read the checks.
3. Tap **Fix 5G on this device** and confirm.
4. Tap **Re-attach (airplane mode, 10 s)**, wait a few seconds, then tap **Check SA now**.
5. Read the **5G standalone (SA)** row and its details. The Telekom note appears there when the SIM or the network is a Telekom one.
6. Still on NSA with every setting open? Tap **Test standalone 5G (about 1 minute)** (see above), then **Copy diagnostics**.

### When something does not work: Copy diagnostics

On Home, **Copy diagnostics** builds a report and copies it. Paste it straight into the chat where you are asking for help, or use **Share diagnostics** to send it from the share sheet. It takes a few seconds; if root is installed it can take up to 20, because it also runs a **root test** and your root manager may show a prompt.

The root test is for the case where Root mode says it cannot create a shell. It runs `su` as an ordinary process, without the app's own root start-up, and says which of these it is:

- **su works** - root itself is fine; the app's own error is in the "Last root start-up error" line.
- **no su reachable** - the phone is not rooted, root is hidden, or the manager has not authorised the app yet. KernelSU and APatch hide `su` from apps that are not on their Superuser list: allow **Pixel IMS 5G Preview** there and try again.
- **su refused the app** - allow it in the manager's Superuser list.
- **no answer** - Magisk shows a prompt on screen. On Xiaomi and HyperOS allow **Display pop-up windows while running in the background** for the Magisk app, or allow the app in Magisk's Superuser tab first.

The report holds the phone and ROM, the SIM's carrier and PLMN, the live radio state (service state, data technology, NR state, IMS, reject cause, raw service state), the allowed-network-type masks, the carrier settings that decide 5G and VoNR, the last attempts to change them and which route each took, Shizuku and root status, the radio-related system properties and this app's own warnings and errors. Each part is read separately: one that cannot be read says why, and the rest is still there.

On a phone that is not a Pixel it asks for the **Phone** permission first, because three sections need it. Allow it; if you refuse, the report is still made and says which lines are missing.

The sections that matter when the app's normal reads come back empty (as they did on the first Xiaomi 12 run, where the service state, every network-type mask and the carrier configuration read as nothing, without an error):

- **Transport self-test.** The same call is made through the route the app reads through (Shizuku or the root bridge) and straight from the app. Its last line says which it is: replies are dropped on the way, or the service itself gives this caller nothing, or all is well.
- **The phone as an ordinary app sees it.** Only Android's public calls: data network type, the display info the status bar is told, service state and the effective carrier configuration. If this says 5G standalone while the app's own check says unknown, the app's reads are what is wrong. NR as the data network type means standalone; LTE with an NR display override means non-standalone.
- **The app's own path** (the last lines of the self-test). What the app itself reads through, on fresh Binder objects: slot index, Binder ping, service state, the allowed-network-type masks for every reason, IMS, cell count and the carrier configuration sizes. If these are filled in while Home still says "unknown", the problem is in how Home uses them; if they are empty too, the reads are what fail.
- **Shizuku shell sections.** Commands run one at a time as whoever the Shizuku server runs as, in a process of their own (a report therefore takes longer): the network-type setting by `cmd phone get-allowed-network-types-for-users`, `cmd phone help`, the 5G lines of `dumpsys telephony.registry`, `carrier_config`, `telephony_ims` and `phone`, and the 5G timeline and matching lines of `logcat -b radio`. Lines about cell locations, phone numbers, messages and calls are dropped. `cmd phone cc get-value` is run only on a ROM that is not built as `user`: on a `user` build Android answers `cc: Permission denied.` even to root, so the report says that instead.
- **Modem and ROM probes, read only.** The list of modem carrier profiles (`oem_sw.txt`: how many, the first lines, the Telekom, Germany and `DE` entries, `mcfg_sw/generic`; it looks in the usual firmware locations and in the mount namespace of process 1 when the shell's own does not have the file, and says what it could not read and why), `getprop` lines about 5G, NSA, SA, VoNR, MBN and MCFG, the matching `settings` entries, and the services and packages of Qualcomm, Xiaomi, IMS and the RIL. They show which carrier profile the modem loaded for the SIM and whether anything on the ROM names SA; they change nothing.
- **Qualcomm telephony calls about 5G modes.** Method names containing Nr, 5G, NSA or Endc, read with `grep` out of the Qualcomm telephony packages and frameworks. It shows whether the vendor stack has a call for choosing standalone or non-standalone 5G, which is what a later version could use. Names only; nothing is called.
- **Magisk's own view of this app** and **Last standalone 5G test**, described above.

It does not read the phone number, IMSI, ICCID, IMEI, serial number, cell IDs or tracking areas. IP and MAC addresses and long numbers that arrive inside raw Android text are masked. Read it before you send it anyway: the carrier and operator names, the band and channel numbers and the time are in it.

### Root mode says it cannot create a shell

On the Xiaomi 12 that was tested, Root mode failed after 30 seconds while Shizuku worked. The report showed why: `su -c id` got no answer, and the app was **not in Magisk's Superuser list**. Magisk keeps one row per app in its own database, and the prompt you tap Allow on is what writes it. When the prompt cannot appear (HyperOS keeps a background app from opening a window unless **Display pop-up windows while running in the background** is allowed for the Magisk app, and a Magisk app that is newer than its daemon, 31.1 against 30.7 there, may not answer at all) no row is ever written and `su` waits until it gives up.

If your Shizuku server runs as root (the Shizuku line of the report says `server uid 0`), you do not need the prompt:

1. Open the access dialog: About, **Change root / Shizuku mode** (it also opens by itself when the app starts without a saved mode).
2. Tap **Grant root with Shizuku** and confirm. The app writes the same row the prompt would have written (`REPLACE INTO policies ... VALUES(<this app's uid>, 2, 0, 1, 1)` through `magisk --sqlite`) and reads it back. The app then appears in Magisk's Superuser list, where you can remove it at any time.
3. It then tries Root mode again at once. If Magisk's **Superuser access** setting is "ADB only" or "Disabled", the app says so instead and does not retry, because no grant can help then: choose Apps only or Apps and ADB in the Magisk app, Settings.

**Root mode now starts through Shizuku first.** When the Shizuku line of the report says `server uid 0`, **Use root** opens its root shell through Shizuku's shell (up to 10 seconds) and only then through `su` (up to 30 seconds). The root service is started on that shell, so no Magisk prompt is involved and it does not matter whether the app is on Magisk's list. If both fail, the dialog names what each one answered, and the report's "Root service ready" line says which route started it when one did. If a root shell opens but the root service does not answer within 20 seconds, the dialog says so and asks you to close the app from the recent apps list before another try: the unfinished start can block the next one until the app's process ends. This route has not run on a phone. It needs a root service that was started from Shizuku's shell to call back to the app, and nothing here proves that works on this ROM. If it fails, send the next report: its section "what Magisk's daemon logged about su" shows what Magisk did with the request, because the cause of the original `su` hang is not proven. Shizuku mode needs none of this.

This works with Magisk only; KernelSU and APatch keep their grants elsewhere, and the app says so when it finds no Magisk program. **Copy diagnostics** has a section "Magisk's own view of this app" with the program and daemon versions, this app's row, the number of rows and the access setting, so you can see what Magisk recorded. Everything root can do is also reachable in Shizuku mode on such a phone, so the grant is a convenience, not a requirement.

### MIUI and HyperOS: settings after a restart

Root settings are saved and re-applied after a reboot by a boot receiver. MIUI and HyperOS can stop an app from starting after a boot. The Setup check **Settings after a restart** has an **Open Autostart settings** button for this. Allow Autostart for the app and set its battery saver to **No restrictions**. The app cannot read these switches, so the check stays "unknown" and never blocks anything.

## What this app cannot do

- **Change the modem's carrier profile.** A Qualcomm modem selects a per-carrier configuration (MBN or MCFG) from the SIM. That decides which 5G modes the modem allows on that operator, and it lives in modem files and non-volatile items that this app does not touch. This is the Qualcomm counterpart of the Tensor `cfg.db`, and nothing here edits it. It was asked for, and left out on purpose: no write path to those items could be checked on a real phone, a wrong write can leave the modem without service, an edit made as root is usually undone when the modem restarts or the ROM updates, and the profile the report shows for a Telekom SIM (`Commercial-DT-VOLTE`) says nothing the app could use about SA. The report's read-only probes and the standalone test's refusal reason are there to show whether the profile is the limit; **Restart modem** is the one modem action offered, and it writes nothing.
- **Book Telekom's option or add your phone to Telekom's list.** Those are on Telekom's side.
- **Spoof the SIM, PLMN, IMEI or country.** It never has.
- **Write vendor properties.** No Qualcomm or Xiaomi property was added to the root service's write allow-list, because none could be checked on a real phone.
- **Prove SA from a status-bar icon.** The app reads the data technology and NR state Android reports. A "5G" or "5G+" label, an NR-available flag or a visible NR cell alone proves nothing.

## Troubleshooting

| Symptom | What to try |
| --- | --- |
| The SA row says the phone is blocking SA | Tap Fix 5G, re-attach, check again. Undo restores the old network-type and 5G settings |
| The SA row says the phone side is open but not on SA | Coverage, Telekom's device list or option, or the modem's carrier profile. In Home → Controls → Bands the **SA only** mode makes the modem try SA alone. If you lose service there, the limit is not these settings: switch back to **Automatic** or use Undo |
| 5G NSA works, SA never appears | Expected on a phone Telekom does not list. Try the free 5G+ Ultra option with a supported app running and check again while it runs |
| Settings vanish after a reboot | Allow Autostart and set the battery saver to No restrictions, then run Fix 5G again |
| IMS is not registered | Restart IMS from the SIM page, or check the VoLTE row in Setup. VoNR and VoLTE calls need IMS |
| Airplane re-attach fails | With Shizuku the shell may not be allowed to switch airplane mode on your ROM: the outcome says whether the setting ever turned on. Switch airplane mode on and off by hand in the quick settings instead (about ten seconds) |
| Root mode says it cannot create a shell | Tap **Copy diagnostics** and read the "Root test" part: it says whether `su` is missing, refusing the app or waiting on a prompt, and names the switch to change. When Shizuku runs as root the app tries it first; the dialog then names what each route answered, and the report adds what Magisk's daemon logged about su |
| Fix 5G says "could not be read back" | The carrier configuration answered with nothing, so the settings can be neither confirmed nor ruled out. Fix 5G then tries the Shizuku shell and the public API, and says which one it read through. Copy diagnostics shows how the change was sent and what Android said |
| Every network-type mask reads 0x0 | That is how an empty reply looks, not a real policy: no phone allows no network type. The app treats it as unreadable and leaves the masks alone |
| A shell section says `cc: Permission denied.` | Android refuses `cmd phone cc` on a ROM built as `user`, even to root. It is not a Shizuku or Magisk problem, and the app does not rely on that command there |
| Test standalone 5G left the phone without service | Tap **Restore my network setting** if it shows, or wait: the timer in its own shell restores the setting about 90 seconds after the test would have ended. If neither happens, set the preferred network type by hand (Settings, SIM cards & mobile networks, your SIM, Preferred network type, 5G/4G/3G/2G automatic) |
| Test standalone 5G says the modem probably never tried | The SIM's modem carrier profile does not enable standalone 5G (or the network gave no reject). It is outside what Android settings can change; see what this app cannot do |

## Field-test checklist

Please record, for one run on the Xiaomi 12 with a Telekom SIM:

- [ ] Phone, ROM and version (for example HyperOS), Android version, and the Telekom tariff and whether 5G+ Ultra is booked.
- [ ] The **This phone** tile and the Setup checks before Fix 5G.
- [ ] The Fix 5G outcome lines, including "5G in the network-type policy".
- [ ] The **5G standalone (SA)** verdict before and after Fix 5G and a re-attach.
- [ ] Whether the verdict changes while a 5G+ Ultra application runs, and what it says afterwards.
- [ ] A saved **Field Test** report. Its "STANDALONE 5G (last sample)" section holds the verdict and findings.
- [ ] Whether the settings survive a reboot, with Autostart allowed.
- [ ] The result of **Test standalone 5G** (worked, or no SA with the 5G lines it listed), and whether the network-type setting was back to normal afterwards.
- [ ] **Copy diagnostics** after Fix 5G and again after the test.

Reports exclude phone number, IMSI and ICCID, but cell IDs and signal values can show an approximate location. Review a report before you share it.

## Verification status

Done in a Linux container, with no phone attached:

- 376 unit tests pass, with 1 test skipped. That skip was already in the suite. 261 of them are new (two older tests went with the update checker's code): device detection (including the cupid case), the carrier profile lookup, the SA verdict rules, the radio-property filter, the Fix 5G planner on non-Tensor phones, the diagnostics report and its redaction, the root probe, the wording for an unreadable service state, the parsing of what `cmd phone cc`, `dumpsys` and the radio log print, the network-type mask names and bits, and the standalone test (a fake phone that understands the two network-type commands and the timer script, covering success, no SA, a refused or dropped write, an interrupted test and a restore that cannot be confirmed), the reading of Magisk's output and the grant (a fake runner that prints each kind of answer, including a row that is not allow and an access setting that keeps apps out), the registration, refusal-reason and 5G-cell readings of the standalone test with the kept result, and a guard that no probe script writes anything and that each one is valid shell, the Shizuku shell wrapper libsu is handed (a fake remote that answers like Shizuku does), the route order and failure texts of Root mode, and a guard that reads the sources and the manifest so the update checker cannot come back.
- `ktlintCheck`, `:app:assembleDebug` and `:app:assembleRelease` pass, which includes R8 and Android lint's fatal-severity checks. The root `ktlintCheck` has no app Kotlin sources, as [building](building.md) notes, so it says nothing about the formatting of the new files.
- Because the documented patched `android.jar` could not be fetched in that container, the build used a stand-in API jar made from Android 16 platform classes (Maven Central `org.robolectric:android-all`). It is a stand-in, not the jar the project's CI uses, so run the CI build as the real check.

**Not done:** running the app on a Xiaomi 12 or any Qualcomm phone, using a Telekom SIM, rendering the new Home and Fix 5G screens, or reading a real SA state. The Shizuku shell route, the public-API fallbacks, the transport self-test, the standalone test, **Grant root with Shizuku** (whether `magisk --sqlite` accepts the write from the Shizuku shell, and whether Magisk 30.7 then lets the app in), **Restart modem** (whether this ROM's telephony service accepts the call), **Root mode through Shizuku** (whether a root service started from Shizuku's shell can call back to the app) and the three new probes (modem profiles, Qualcomm radio calls, Magisk's log) have never run on a phone. Nor has the removal of the update checker been seen on one: it was checked by the build and by tests that read the sources. Whether a timer started from a Shizuku shell outlives the app on HyperOS, and whether a 5G-only setting makes this modem try SA, are both unverified; the exact output of `cmd phone cc` on Android 16 is unverified too (the parsing is deliberately loose and the report keeps the raw text). The app's earlier empty reads were traced to a likely stale cached Binder, which is a hypothesis until a report from the new build shows the app's own path filled in. The SA rules are written from how Android reports NR and NSA state and from Telekom's public pages, and none of that has met real hardware yet.

## How it is built

| File | Role |
| --- | --- |
| `DeviceProfile.kt` | Detects Tensor Pixel, Xiaomi and Qualcomm or MediaTek modem families from `Build` fields |
| `CarrierProfile.kt` | Operator-specific guidance, so far Telekom Deutschland (26201, 26206) |
| `StandaloneReadiness.kt` | Pure rules that turn the live readings into the SA verdict, findings and next steps |
| `XiaomiSettings.kt` | Opens the MIUI and HyperOS Autostart and battery screens, with fallbacks |
| `RadioPropertyFilter.kt` | The read-only property filter for diagnostics, widened to Xiaomi ROM and Qualcomm IMS names |
| `FiveGFix.kt`, `FiveGFixViewModel.kt`, `components/FiveGFixCard.kt` | The Fix 5G plan, flow and Xiaomi card |
| `ShizukuShell.kt`, `ShellCarrierConfig.kt` | Commands run as the Shizuku user, in a process of their own, and the loose parsing and building of `cmd phone cc` get-value and set-value |
| `ShellDiagnostics.kt`, `TransportSelfTest.kt`, `PublicApiView.kt` | The report sections: shell commands cut down to the 5G lines, the same call through the app's route and straight from the app, and the phone as an ordinary app sees it |
| `SaTrial.kt`, `NetworkTypeMasks.kt` | The standalone test: the save, timer, 5G-only write, watch and verified restore sequence with its shell scripts, and the network-type bitmask names the shell prints and takes |
| `DiagnosticsCollector.kt`, `DiagnosticsReport.kt`, `RootProbe.kt` | The report itself, its redaction and log filter, and the `su` probe (with the process runner the shell route shares) |

Tensor behaviour is unchanged: the Tensor device list, the modem patches and the Pixel report layout are the same as before.
