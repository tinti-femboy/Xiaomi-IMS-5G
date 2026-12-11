# Changelog

### Unreleased - Xiaomi 12 (cupid) and Telekom 5G+ support

- Root support for Xiaomi phones with a Qualcomm modem, written for the Xiaomi 12 ("cupid") on Telekom Deutschland. **It has not been run on that phone or with a Telekom SIM.** Read the [guide](docs/xiaomi-5g-sa.md), which includes what Telekom's own pages say about 5G+ and a field-test checklist.
- **Root mode no longer reads empty on the Xiaomi 12.** Started through Shizuku's root shell, the root service ran but every Binder it forwarded (carrier config, phone, isub) answered with an empty reply, so every control said "The device did not accept this change.". The app now asks each forwarded service for its interface name first and, when that comes back empty and Shizuku is running, reads and writes that service through Shizuku (also root) instead. Copy diagnostics names the services this was done for. The cause inside the root process is not proven; this was not run on the phone.
- **"No valid subscription found" in the standalone test.** In Root mode the SIM slot came back as 0 for a SIM in slot 2, so `cmd phone` was pointed at an empty slot. The slot is now asked the plain way (`SubscriptionManager.getSlotIndex`, made as this app) before the forwarded lookups.
- New device profile: Xiaomi, Redmi and POCO phones are told apart from Tensor Pixels, with the modem family (Qualcomm, MediaTek, Shannon) read from `Build`. The Tensor device list and its behaviour are unchanged.
- Fix 5G on a non-Tensor phone applies only the Android-side settings (VoLTE, VoNR, LTE+ icon, NSA + SA availability) and adds 5G and 4G back to the User and Carrier allowed-network-type masks if they leave one out. The Tensor modem patches (`cfg.db`, UE capability table) are hidden there instead of offered.
- New **Check SA now**: reads the live state and says whether the phone is on 5G SA, on NSA, blocked by a setting on the phone (Fix 5G opens it), or open on the phone side but not on SA. It never treats a "5G" icon as proof.
- New **Re-attach (airplane mode, 10 s)**. With root it restores airplane mode if the change fails half way. With Shizuku it starts the cycle in a shell of its own, so the phone comes back online even if HyperOS ends the app in between, and it checks the airplane-mode setting to confirm the cycle ran.
- Telekom Deutschland (26201, 26206) gets a note in the SA check: "5G+" is Telekom's name for its standalone 5G, and its price list and press pages tie access to a booked option (5G+ Ultra; 5G+ Gaming in 2025), a phone on its supported list and an app that uses it. The app cannot book that option or change the modem's carrier profile.
- Setup: the Tensor "Modem region patch" check is no longer shown on other phones. On Xiaomi a non-blocking **Settings after a restart** check opens the MIUI / HyperOS Autostart screen.
- Field-test reports from other phones carry the device family and a "STANDALONE 5G" section. The Samsung OEM RIL node is no longer queried on a known Qualcomm or MediaTek modem.
- New **Copy diagnostics** and **Share diagnostics** rows on Home: one tap builds a text report and puts it on the clipboard (or the share sheet) to paste into a chat. It reads the phone, SIM, radio state, carrier configuration, the Shizuku and root status, this app's own log and a **root test** that runs `su` as a plain process and says whether `su` is missing, refusing this app or waiting on a prompt. A section that cannot be read says why instead of being left out. It leaves out phone number, IMSI, ICCID, IMEI, serial number and cell IDs, and masks IP addresses, MAC addresses and long numbers that arrive inside raw Android text.
- Honest messages. Fix 5G now says "could not be read back" when the carrier configuration answers with nothing, instead of reporting each setting as unconfirmed, and says "still off after the change" when it did read it. It records how each change was sent and how that ended. On phones other than Pixels a change that fails or cannot be seen is sent the other way too. The SA check no longer calls a service state it could not read "No cellular service", and tells apart radio off, emergency calls only and no service. Home's IMS line does the same on phones other than Pixels: it asks the ordinary-app service state when the privileged one answers nothing, and says the state could not be read instead of "The SIM has no cellular service".
- The root start-up keeps the reason it failed (with the exception class) for the diagnostics, and the manifest lists the common root managers so the report can say which one is installed.
- **A second way in for phones where Shizuku's forwarded reads come back empty** (found on a real Xiaomi 12: service state, network-type masks and the carrier configuration all read as nothing, without an error, while requests went through). Commands now also run as the Shizuku user in a process of their own (`ShizukuShell`), which does not depend on that forwarding:
  - Copy diagnostics gains a **Transport self-test** (the same call made through the app's route and straight from the app, so a route that drops replies is told apart from a service that answers nothing), a section **as an ordinary app sees the phone** (public calls only: network type, display info and the effective carrier configuration), and Shizuku shell sections (`cmd phone cc get-value`, `cmd phone help`, `dumpsys telephony.registry`, `carrier_config`, `telephony_ims`, `phone`, and the 5G lines of `logcat -b radio` with the 5G timeline).
  - Fix 5G reads its settings back through `cmd phone cc get-value` when the normal read is empty, and says so. As a last route after the two Binder routes, a change that Android does not show afterwards is sent with `cmd phone cc set-value -p` (and without `-p` if refused). What that command prints is not documented, so the parsing is loose and the report keeps the raw text. **Not on a ROM built as `user`:** see the next block, Android refuses `cmd phone cc` there.
  - On phones other than Pixels, a carrier configuration or service state that comes back empty is read again as an ordinary app does (needs the Phone permission, which Copy diagnostics now asks for). The SIM slot is taken from the subscription list, because the single slot lookup can read 0 whatever the slot is.
- **Safer Undo and network-type changes when reads are empty.** A network-type mask of 0 is what an empty reply looks like, never a real setting: it is no longer saved for Undo, no longer used to build a new mask, and no longer reported as "5G blocked". An unreadable carrier configuration is no longer saved as an empty list of 5G modes. Fix 5G says the policy "was left as it is" instead of guessing.
- The report leaves out the `is not a Binder object` / `markForBinder` log pairs Android writes for every forwarded call (they pushed the useful lines out of the log window), counts them in one line, removes plain `ci=`, `tac=`, `lac=` and coordinate fields, and no longer runs `getenforce`, whose only effect was an SELinux denial in the log.
- **What the second Xiaomi 12 report showed, and what changed because of it.** The phone is on 5G NSA (the display info says LTE with an NR override) and every Android-side setting is open (user and carrier network-type masks `LTE|LTE_CA|NR`, VoNR on, NSA and SA in the carrier configuration, device NR capability `[1, 2]`), yet it never gets SA, and its modem profile for the Telekom SIM is `Commercial-DT-VOLTE`. The Fix 5G overrides did reach Android through the instrumentation route; the "unconfirmed" outcome was the carrier configuration reading empty for a few seconds after the change.
  - **Test standalone 5G (about 1 minute)** on the Fix 5G card, for a phone other than a Tensor Pixel and only with a Shizuku shell. It is the experiment that tells "the phone and modem can do SA" from "they never try". It saves the SIM's network-type setting, starts a restore timer in a shell of its own, sets the SIM to 5G only, watches the data technology every 2 seconds (SA worked means two readings in a row on NR), puts the setting back and reads it back, trying up to four times. The result is one of: **Standalone 5G worked**; or **No standalone 5G**, with the 5G lines of the radio log (reject causes) or, when there are none, "the modem probably never tried: standalone 5G looks switched off in its carrier profile for this SIM"; or, when the phone never answers what it is registered on at any reading (for example without the Phone permission, which the test asks for first), "the test shows nothing either way" rather than blaming the modem. If the app is closed in the middle, the timer restores the setting. If a restore cannot be confirmed, the saved note stays, a red **Restore my network setting** button appears and the confirmation says how to put it back by hand in Settings. Calls and data stop for up to a minute if SA is unavailable.
  - **`cmd phone cc` cannot work on this ROM.** Android's own `TelephonyShellCommand` answers `cc: Permission denied.` on a ROM whose build type is `user` (the Xiaomi 12's is), even to root. Copy diagnostics no longer runs it there (it says so), and Fix 5G no longer tries it as a read-back or a last-resort write there. The network-type commands (`cmd phone get-allowed-network-types-for-users` and `set-allowed-network-types-for-users`) have no such block: Copy diagnostics prints the user mask through them, and the report falls back to them when the normal read of the user mask is empty.
  - **Shizuku shell commands now run one at a time.** Run together on the Xiaomi 12 their output mixed (a `cc: Permission denied.` line turned up under another section, and `cmd phone help` printed nothing).
  - **The app's own reads came back empty while the transport self-test, which makes the same calls on fresh Binder objects, worked.** The likely cause is a cached interface whose Binder went stale; this is not proven. On phones other than Pixels in Shizuku mode the app now looks the services up again for every call (`ServiceManager`, then the framework's own lookup) and keeps no cache. The self-test gains a section **The app's own path**: slot index, Binder ping, service state, the allowed-network-type masks for every reason, IMS, cell count and the carrier configuration sizes, as the app itself reads them, so the next report shows whether this fixed it.
  - **More read-only probes for the question "does this modem's Telekom profile allow SA":** the modem's carrier-profile list (`oem_sw.txt`: line count, first lines, the Telekom, Germany and `DE` entries, `mcfg_sw/generic`), `getprop` lines about 5G, NSA, SA, VoNR, MBN, MCFG, VoLTE and carrier policy, the matching `settings` entries, and the services and packages of Qualcomm, Xiaomi, IMS and the RIL. Nothing is written. The carrier-configuration and IMS dumps no longer collapse repeated lines (the repeats were the different SIMs) and keep the `Phone Id` and `subId` lines so a value can be matched to its SIM; the dump limit rose from 140 to 400 lines.
  - **Fix 5G waits longer for the carrier configuration to load again after a change** (six reads one second apart for the read-back, eight reads 750 ms apart before it calls a change "not shown").
  - **An empty answer is not an unregistered IMS.** Check SA says "IMS registration not readable" when the answer for IMS came back empty, and keeps "IMS not registered" for a readable no.
- **What the third and fourth Xiaomi 12 reports showed, and what changed because of it.** Shizuku on that phone runs as root (`uid 0`, context `u:r:magisk:s0`), yet Root mode failed: `su -c id` got no answer in 20 s, and the app was not in Magisk's Superuser list (the Magisk app is 31.1, the daemon 30.7). The reports also showed a Telekom SIM camped on LTE with 5G NSA, every Android-side gate open, and a standalone test that left the phone without service for the minute it ran, with the reason not kept.
  - **Grant root with Shizuku** in the access dialog, shown when the Shizuku server runs as root. It writes the row Magisk's own prompt would have written (`REPLACE INTO policies ... VALUES(<this app's uid>, 2, 0, 1, 1)` through `magisk --sqlite`), reads it back, and tries Root mode again at once. It asks first, only ever touches this app's own row, and the app then shows in Magisk's Superuser list, where it can be removed. When Magisk's "Superuser access" setting is "ADB only" or "Disabled" it says so and does not retry. Magisk only; the app says so when it finds no Magisk program.
  - Root mode's failure text now says what usually causes it (the prompt cannot appear or the app is not on the allow list; on HyperOS allow "Display pop-up windows while running in the background" for the Magisk app) and the dialog says how long it waits (30 s). The dialog also tells a Shizuku-as-root phone that everything root does already works in Shizuku mode.
  - Copy diagnostics gains **Magisk's own view of this app** (program and daemon versions, this app's row, row count, Superuser access setting; read through the Shizuku shell when it runs as root) and **Last standalone 5G test**. "Mask unreadable" for the network-type reason "test" now reads "not set" (Android answers that reason with an error until something sets it).
  - **The standalone test records why it failed.** Every 2-second reading now also carries the packet-data registration state, the network's refusal reason where Android reports one (a 3GPP reject cause, shown with its meaning: #7 services not allowed, #11 PLMN not allowed, #27 N1 mode not allowed, #31 redirection to 4G, and others) and the number of 5G cells the modem lists. The result says what they add up to: a refusal by the network (not something a phone setting can overrule, with the Telekom note), no 5G cells at all (no coverage or no scanning), or cells without a registration or a refusal. The old "the modem probably never tried" line is kept for a test that has nothing but "no service". The last result is kept in its own preferences file and is part of Copy diagnostics.
  - **Restart modem** on the Fix 5G card (root or Shizuku, phones other than Tensor Pixels): `ITelephony.rebootModem` through the privileged binder, the call behind `cmd phone restart-modem`, which a "user" ROM refuses at the shell but not at the service. The modem starts again and picks its carrier profile for the SIM afresh. Calls and data stop for about half a minute. Nothing is written to the modem.
  - **No modem profile or NV write was added, on purpose.** It was asked for. None of the write paths could be checked on a phone, a bad write can leave the modem without service, and an edit made as root is usually undone by the next modem restart or ROM update. Two new read-only probes help decide it: the modem-profile probe now looks in the usual firmware locations and in the mount namespace of process 1 (`/readonly/firmware/image/...` was not readable from the Shizuku shell) and lists the profile files whose path names Telekom, DT or Germany with their sizes; a second probe reads method names about 5G modes (Nr, 5G, NSA, Endc) out of the Qualcomm telephony packages with `grep`, which shows whether the vendor stack has a call for choosing SA or NSA.
  - A guard test checks that no probe script writes a file, runs a changing command or touches the carrier configuration, and that every probe script is valid shell (checked with the shells present on the build machine).
- **The update checker against the original project is gone.** The app no longer asks GitHub for a release, no longer downloads or installs an APK, shows no update notification, and has no "Check for updates" button. Removed: the release lookup on the original project's GitHub Releases, its six-hourly background check, the download and install flow with its receiver, the update status rows in About, the notification prompt at start-up, and the `REQUEST_INSTALL_PACKAGES` and `POST_NOTIFICATIONS` permissions. About now shows the installed version and the changelog bundled in the app ("View what's new"; it also appears once after an update). "Report a bug" and the guide links still open the original project's pages in the browser, and the app makes no request to follow them. What still reaches the network is only what a person starts in the field test: Google's connectivity check (`connectivitycheck.gstatic.com`) and, in the Pixel 10 run, a Cloudflare speed test. A guard test reads the sources and the manifest, so the checker cannot come back by accident.
- **Root mode through Shizuku.** On the Xiaomi 12 the "Use root" button failed even after Magisk showed the app as allowed: `su -c id` got no answer, so the app waited for the whole time and gave up with "Unable to create a shell". When the Shizuku server runs as root (the report's Shizuku line says `server uid 0`), Root mode now opens its root shell through Shizuku's shell first (10 seconds) and uses `su` only if that does not give UID 0 (30 seconds). The root service is then started the way libsu always starts it, on that shell, so no Magisk prompt is involved. A Shizuku remote process answers `exitValue()` with a plain `IllegalArgumentException` where libsu expects `IllegalThreadStateException` for "still running", so the shell is wrapped (`RemoteShellProcess`) to translate it. If both routes fail the dialog says what each one answered. A root shell that opens but never produces the root service no longer leaves the dialog on "Connecting" for good: after 20 seconds it says so and asks you to close the app before another try, because libsu keeps the unfinished start until the app's process ends (read from its bytecode, not seen on a phone). The report's "Root service ready" line says which route started it. **This has not run on a phone.** Whether a root service started from Shizuku's shell can call back to the app is untested, and Shizuku mode needs none of it.
- Copy diagnostics gains **what Magisk's daemon logged about su**: the last 60 log lines from `magisk` or `su:`, read through the Shizuku shell, or a line saying the log holds none. It only reads. It is there so the next report shows what Magisk did with the app's request, because the real cause of the `su` hang is not proven.
- Not changed: the root service's six-property write allow-list, the app version and the in-app release notes. No Qualcomm or Xiaomi vendor property or modem file is written.
- 261 new unit tests (376 in all, 1 skipped as before). Two older tests went with the code they covered: the one for the GitHub release lookup and the one that turned a GitHub release's notes into a changelog. The new ones cover the Shizuku shell wrapper and the route order and failure texts, the root-service timeout text, the Magisk log probe, and a guard that reads the sources and the manifest so the update checker cannot come back. The build was checked with a stand-in API jar, not the project's patched one: run CI for the real check. None of the new shell, public-API, self-test, standalone-test, Magisk-grant or Restart-modem code has run on a phone yet.

### 2.3.2 - Root & 5G guide, Built by Nadeeja Nirmala, new icons

- The [Pixel IMS 5G guide](https://barrylk.github.io/pixel-ims-5g-guide/) (firmware finder, Magisk / KernelSU Next rooting, Play Integrity, 5G setup) opens from Home, About and the Fix 5G card when the phone needs root.
- The main tabs show "Pixel IMS 5G · Built by Nadeeja Nirmala" with the NN mark; About opens with the NN logo, drawn as a vector so it reads in light and dark.
- Lucide line icons (ISC) across the app, matching the guide; About rebuilt in the Clear Glass style with website, GitHub, Facebook and LinkedIn links.
- Fixes: the first tab is labelled Home to match its page; About's download, bug-report and notification rows no longer all use the gear icon.
- See the [release notes](.github/release-notes/v2.3.2.md).

### 2.3.1 - Shizuku guidance for Fix 5G, Android 18 groundwork

- Fix 5G tells Shizuku users what their phone needs: Pixel 6 to 8 are covered by the carrier settings; a Pixel 10 in Sri Lanka needs root for the 5G band patch; Pixel 9 / 10 elsewhere need root to check. Shizuku cannot read or mount modem files (verified on a Pixel 7 Pro, Android 17, as uid 2000 / `u:r:shell:s0`).
- Hidden telephony calls (SIM lookups, network-type mask, carrier config read and root write) fall back to a name-and-type match if Android 18 changes their signatures, instead of crashing.
- Hidden-API access is requested once per process (Android 17 warned that repeat requests will be rejected).
- See the [release notes](.github/release-notes/v2.3.1.md).

### 2.3 - Fix 5G, Pixel 10 Pro XL 5G fixed, Clear Glass

- New **Fix 5G on this device** button on Home: checks whether the phone tells the tower its 5G bands, then turns on VoLTE, VoNR, the LTE+ icon, LTE+ and 5G NSA + SA and installs only the modem patches the phone needs.
- **Pixel 10 Pro XL 5G fixed.** The modem's network-to-capability table (`ap_plmn_mapping.binarypb`) had no entry for Sri Lanka, so the default profile reported no EN-DC band combinations. The new 5G band patch (`pixelims5g_uecap`) adds the country to the `IN_GEN` profile. Field-tested on Dialog n78: 5G NSA on B1 + B3 + B41 + n78, up to 535 Mbps down.
- Manual patches: install the original carrier database fix, the 5G band patch, or both, and remove either.
- Clear Glass redesign across the app.
- Pixel 10 one-button 5G field run with modem DM logs, speed tests and signal samples.
- Special thanks to Sanjana Perera (S & R Technologies and Cellular) and a new Fund this project section.
- See the [release notes](.github/release-notes/v2.3.md).

### 2.2.10 - KernelSU late-load support

- The regional modem patch now works with KernelSU late-load (temporary root) instead of refusing it ([#23](https://github.com/barrylk/Pixel-IMS-5G/issues/23)). The same verified single-file bind runs, and the app explains that the modem read the stock database at boot and that temporary root must be reapplied after each reboot.
- The radio log summary no longer calls a capability log without band combinations an empty capability; it is a feature/bandwidth table.
- The Pixel 10 Pro XL 5G issue remains open.
- See the [release notes](.github/release-notes/v2.2.10.md).

### 2.2.9 - clearer radio log summary

- Fixes the radio log summary's EN-DC list, which in 2.2.8 matched ordinary registration lines that merely print `isEnDcAvailable`.
- New 5G / EN-DC timeline with changes only: NR advertised and EN-DC available per SIM with the serving channel, NetworkTypeController transitions, status-bar 5G changes, RIL EN-DC capability lines and SCG failures. Bursts of duplicate reports collapse to where they settled.
- Shows the last boot time and marks each modem capability log as at, since or before the last boot.
- The Pixel 10 Pro XL 5G issue remains open.
- See the [release notes](.github/release-notes/v2.2.9.md).

### 2.2.8 - radio log capture

- New root-only **Radio log capture** in Field Test: saves the vendor RIL logs (sit-ril), the modem's UE-capability logs, extended radio logs, the radio log buffer and telephony state to a ZIP in Downloads, with a Share button. Read-only; nothing is enabled or changed.
- Shows the modem's EN-DC capability events with cause codes and decodes each capability log into the LTE + 5G combinations the phone offered the network.
- Identifiers (IMSI, ICCID, IMEI, phone numbers, IP addresses) are redacted by default; binary RIL files that cannot be redacted are skipped while redaction is on.
- The Pixel 10 Pro XL 5G issue remains open; this release adds the tool to diagnose it.
- See the [release notes](.github/release-notes/v2.2.8.md).

### 2.2.7 Liquid - redesigned app and detailed live monitor

- Liquid Glass redesign of Home and Network, in light and dark, with plain-language explanations.
- Network shows every current LTE CA carrier with its band, channel, PCI, bandwidth and signal readings; totals follow each sample and Android's retained summary is labelled separately.
- Separates the LTE anchor, active 5G carrier and nearby cells; reports "5G advertised · LTE only" when the modem says EN-DC is unavailable. Never borrows another SIM's readings.
- Fixes raw service-state text and numeric carrier titles such as `413-02`.
- Home holds setup, access, enabled settings and modem compatibility; live readings moved to Network.
- Adds Pixel 8a, Pixel 9a, Pixel 10 and Pixel 10a to the modem-patch device list. Field-test reports include the hardware SKU.
- Known limitation: some Pixel 10 Pro XL users still stay on LTE where other phones get n78; not fixed in this release.
- See the [release notes](.github/release-notes/v2.2.7.md).

### 2.2.6 - combined root compatibility and field-test fixes

- Combines the working 2.2.5 root build with all diagnostic fixes from the public 2.2.1 release; version code 38 upgrades both build lines.
- Preserves shell-resolved root startup, queued permission requests and Binder identity handling for KernelSU and Magisk.
- KernelSU binds only `cfg.db` at boot without a metamodule, with hash/SELinux checks, a read-only remount and rollback on failure. Magisk and APatch keep their existing installation paths.
- Setup distinguishes active, staged and stale patches and supports firmware revalidation.
- Field-test reports distinguish callback registration failure from no delivered events, and separate missing serving cells, conflicting CellInfo and unmatched device-global physical channels.
- See the [release notes](.github/release-notes/v2.2.6.md) for update signing and revalidation instructions.

### 2.2.0 - liquid glass, the modem patch up front, and issue fixes

- **Liquid glass UI** in light and dark, with an in-app System / Light / Dark switch in the top bar.
- **The 5G regional modem patch leads Setup** as soon as root is granted, with its prerequisites checked and one install button. Every install goes through the confirmation dialog.
- **KernelSU and APatch** can install the modem patch, not only Magisk ([#13](https://github.com/barrylk/Pixel-IMS-5G/issues/13)).
- **Reapply after reboot** for Shizuku mode, opt-in on SIM Config ([#6](https://github.com/barrylk/Pixel-IMS-5G/issues/6)).
- **Fixed:** the app crashing after applying a setting on Android 17 QPR2 ([#7](https://github.com/barrylk/Pixel-IMS-5G/issues/7)), and settings wrongly reported as "did not accept" ([#14](https://github.com/barrylk/Pixel-IMS-5G/issues/14)).
- **Fixed:** the modem patch failing with "Unable to find app for caller" ([#15](https://github.com/barrylk/Pixel-IMS-5G/issues/15)); install errors now show on the card.
- **Fixed:** NSA 5G reported as not connected; root mode passing the access check through a Shizuku grant; pages stuck on "no SIM" when SIMs loaded late; buttons left disabled after rotating mid-action.

### [2.1.0](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v2.1.0) - task-first setup

**The app opens on the question you actually have.** Every version until now opened on a settings list,
which assumes you already know which of twenty switches is holding 5G back.

- **Setup screen.** Runs the checks that have to pass for 5G on this SIM, in dependency order, and names
  the single one that is blocking: privilege, IMS support, VoLTE, NR architecture, band selection, VoNR,
  the Magisk modem region patch, whether an NR cell is actually registered, and whether IMS registered.
- **One-tap fixes.** Each failing check carries its own action - enable VoLTE, set NR to NSA + SA, enable
  VoNR, apply the modem patch, restart IMS, or jump to band selection.
- **Outcomes, not just settings.** The last two checks report what the radio is actually doing, so the
  screen ends with evidence rather than intent.
- **Nothing was removed.** Every individual switch is one tap away under *Expert settings*, and the
  previous overview keeps its own route.

**The panels are visible now.** 2.0's glass was ported from a web prototype where every panel also had
`backdrop-filter: blur()` behind it. Android has no backdrop blur, and the alpha values came across without
it - a 7% white fill over a near-black ground lands about ten levels above the background, which is an
outline, not glass. The fill now carries roughly three times the alpha, the ground is lifted off the void
so panels have something to sit above, and a one-pixel sheen along the top edge stands in for the highlight
the blur used to give.

### [2.0.0](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v2.0.0) - live network monitor, new interface

**Network monitoring.** The app could already read every field a cell monitor shows, but only as a one-shot
snapshot taken when a page happened to open. 2.0 turns that into an actual monitor.

- **Live sampling.** A new Network tab samples the radio every three seconds. Serving cell with the full
  parameter set, the LTE anchor when the phone is on NSA, and every cell in view sorted by strength.
- **Signal history.** A rolling plot of the last ninety RSRP samples with min, mean and max. A dropout has a
  shape, and the shape is the diagnosis.
- **Cell log.** Handover, band change, NR leg up and down, service lost, and drops of 12 dB or more - each
  timestamped. Only real transitions are logged; a log that records every sample is a log nobody reads.
- **Parameter grid.** PCI, EARFCN / NR-ARFCN, TAC, cell ID, RSRQ, SINR, CSI-RSRP, CSI-SINR, RSSI, CQI,
  bandwidth and timing advance.
- **Nothing was removed.** The attach trace, physical channels, TelephonyRegistry log and CarrierConfig diff
  keep their own route, reachable from Network under *Deep diagnostics*.

**Interface.** Rebuilt again, this time with depth.

- A lit navy-teal ground with frosted panels over it. 1.0.9 was flat and neutral; translucency needs something
  to be translucent over, which is what the original glass theme lacked.
- An animated swept-arc gauge for the headline reading, with the quality ramp driving its colour.
- **Chakra Petch** and **JetBrains Mono** now ship with the app, so display type and measurements have real
  faces instead of whatever the device happened to substitute.
- Corner radii return to 18-26dp, and the navigation bar floats again - as frosted glass with a lit edge,
  matching the panels rather than the opaque pill of earlier versions.
- Instrument tokens (panel fill, hairline, the good/fair/poor ramp) live in their own theme layer rather than
  being squeezed into approximate Material roles.

### [1.0.9](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.9) - new interface

- **A completely new look.** The violet/blue/cyan glassmorphism is gone: no gradient backdrop, no
  colour blobs behind the content, no translucent cards. The app now uses a neutral instrument
  palette — grey carries the structure, one blue is the accent, and colour is spent only on signal
  state, so a green reading means something.
- **Readings are monospaced.** Band numbers, physical-channel captures, diagnostic values, the
  TelephonyRegistry event log and root evidence use a fixed-width face, so digits keep their columns
  as a live measurement updates.
- **Organised, not cluttered.** Property rows no longer each draw their own floating card. Related
  controls are grouped into panels with hairline dividers — SIM Config is now Network, Calling,
  Status bar, quick tiles and miscellaneous rather than one undifferentiated scroll.
- **Navigation bar redesigned.** The floating 28dp rounded pill with its shadow and spring-animated
  icons is now a flush bar with a hairline above it, with selection shown by colour alone.
- **Better light mode.** Signal colours are tuned per theme instead of one value serving both, and
  four hard-coded greens that were never in the palette are gone.
- **Pages open faster.** The page-header entrance animation is removed; it delayed the first reading
  by roughly 400 ms on every page open.
- Corner radii top out at 16dp, where the old scale began. Dynamic colour is deliberately not offered:
  the palette carries meaning, and wallpaper-derived hues would decide the signal colours.

### [1.0.8](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.8) - honest SIM Config controls

- **Switches tell the truth.** Every SIM Config control now writes, reads the value back, and only
  then settles. A setting the modem refuses reports why, instead of quietly moving to the position
  you asked for. This is the same class of problem as the `1.0.6` fix, one layer up.
- **No more freezing on toggle.** Privileged writes no longer run on the interface thread. Toggling
  a setting cannot hang the app or trip an ANR while the root or Shizuku call is out.
- **Settings survive rotation.** The page state moved into a `ViewModel`, so rotating the phone or
  switching light/dark no longer throws away the page — or a change still being applied.
- **Tidier page.** Controls are grouped into Network, Calling, and Status bar sections rather than one
  undifferentiated scroll, and each shows an *Applying…* state while its write is in flight.
- **Faster load.** The page reads the carrier configuration once instead of roughly thirty times, and
  the reflection scan over every `CarrierConfigManager` field is gone — its result was never used.
- The privileged operations that pause mid-sequence (easy mode, root force, Google-defaults restore,
  the Shizuku regional patch, Tensor CA, undo) are now `suspend`, so the compiler enforces that they
  stay off the main thread rather than each caller having to remember.
- **Please re-check your settings after updating.** Every SIM Config control was rewritten here. Open
  SIM Config once and confirm your VoLTE, VoNR, and band choices still read correctly.

### [1.0.7](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.7) - internal cleanup

- **Much smaller download.** Code shrinking (R8) and resource shrinking are now enabled, and fourteen unused libraries have been removed. The release package drops from about 54 MB to roughly 3 MB.
- **No feature changes.** Root and Shizuku behaviour, band selection, the regional modem patch, and field test are all unchanged. Nothing about the 5G workflow is different.
- **Automated build checks.** Every push is now compiled, linted, and unit tested on GitHub before a release can be cut.
- One test-only dependency was added so unit tests keep a real `org.json` implementation on the JVM.

### [1.0.6](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.6) - small bug fixes

- Fixed VoNR, VoWiFi, enhanced-data-icon, and other Root SIM controls replacing
  one another when changed separately.
- Root mode now saves one complete CarrierConfig profile per SIM and restores
  it after reboot, user unlock, app update, or Root service reconnect.
- **Restore Google defaults** also clears the saved Root profile.
- Shizuku remains session-only and may reset after reboot, as intended.

### [1.0.5](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.5) — small update

- Added the **VoLTE Fix**: Root mode now displays a compact boxed VoLTE badge
  in Android's right-side status area only while IMS is registered over LTE or
  NR.
- Added a separate live VoWiFi indicator that appears only for real IMS over
  IWLAN. Neither indicator creates an ongoing notification.
- Added a reversible, per-SIM **Root VoWiFi repair** that opens Android WFC
  gates, selects Wi-Fi preferred, restarts IMS, and reads the result back.
- Added actionable VoWiFi diagnostics for missing IMS data profiles, ePDG
  timeouts, DNS failures, and carrier IKE authentication rejection.
- Expanded field reports with the effective VoWiFi setting, IMS transport,
  IWLAN state, Wi-Fi state, and sanitized recent failure evidence.

### [1.0.4 rev](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.4r)

- Added prominent, step-by-step **How to enable 5G** instructions inside the
  app for Root and Shizuku users.
- Documented the complete Root path: Automatic bands, Force NSA, Root Force,
  Magisk regional modem compatibility install, reboot, and field verification.
- Documented the complete Shizuku path: Automatic bands, Force NSA, Easy Mode,
  reversible regional profile, Monitor, and Field Test.
- Clarified that Shizuku opens Android-side gates but cannot replace Tensor
  `cfg.db`; modem-policy rejection may still require the Root/Magisk patch.
- Fixed OTA comparison so `1.0.4r` is recognized as newer than `1.0.4`.

### [1.0.4](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.4)

- Added a versioned liquid-glass **What’s New** experience after OTA updates,
  with semantic colors highlighting features, improvements, fixes, and
  important limitations. The current changelog can be reopened from **About**.
- Persisted the GitHub target version and release notes across Android’s
  installer, with an embedded structured fallback for sideloaded or interrupted
  updates.
- Redesigned the complete interface with premium typography, calmer spacing,
  semantic radio-status colors, refined glass surfaces, and restrained motion.
- Replaced the Material bottom navigation with fixed, perfectly centered icon
  slots and stable labels, and added the **by Nirmala** app signature.
- Added reversible Wi-Fi isolation for Monitor and Field Test, with fail-closed
  behavior and automatic restoration.
- Expanded reports with OS/build identity, operational PLMN, evidence
  provenance, NR/EN-DC semantics, IMS/callback coverage, readable policy gates,
  and sanitized root modem deltas.
- Added an honest regional-5G Shizuku limitation notice for stock Pixel OS and
  alternative Pixel operating systems.

### [1.0.3](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.3)

- Added automatic GitHub release checks at startup and periodically in the
  background.
- Added a polished **New version x.x.x is available** Android notification,
  shown once for each newer release.
- Added an **Update now** notification action that opens the in-app GitHub
  updater directly.
- Added live download percentage and pending, paused, completed, and failed
  states inside the app.
- Added a secure installer handoff after the signed APK finishes downloading,
  including Android's unknown-app-source permission flow when required.
- Preserved the established package name and OTA signing identity, allowing
  existing installations to update without uninstalling.

### [1.0.2r](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.2r)

- Reorganized the app into **Home**, **Controls**, **Monitor**, and
  **Field Test** so IMS/5G and band controls are easier to find.
- Restored the complete IMS, 5G, LTE+, carrier aggregation, radio-profile, and
  LTE/NR band-selection controls in their dedicated sections.
- Added standard and Aggressive 5G field-test modes with detailed evidence
  capture, small connectivity checks, automatic restoration, and sanitized
  report export.
- Prevented Pixel 6 band-page crashes when Android rejects system-selection
  channel readback. Callback-confirmed selection remains usable on supported
  Android 16 and Android 17 builds.
- Made Shizuku Automatic Bands failures non-fatal and clearly report modem or
  Android restrictions instead of closing the complete regional profile.
- Added the in-app **How to use** guide and updated interface screenshots.

### [1.0.1](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.1)

- Added the reversible Shizuku regional compatibility profile for Android 16
  and Android 17.
- Added verification of effective NR modes and network gates instead of
  treating a successful Binder call as proof that the modem accepted a change.
- Added documented Dialog Sri Lanka n78 NSA field results and a real-world
  speed-test example.
- Clarified which Android-side VoLTE, VoWiFi, LTE+, band, and field-test
  functions work with Shizuku and which Tensor modem changes remain root-only.

### [1.0.0](https://github.com/barrylk/Pixel-IMS-5G/releases/tag/v1.0.0)

- Promoted the project to its first stable release under
  `com.nirmala.pixel5gims`.
- Expanded the privacy-labelled 5G field-test dump with NR frequency,
  registration, CarrierConfig, callback, cell, IMS, and sanitized privileged
  evidence.
- Added the validated, reversible Magisk Tensor regional modem compatibility
  patch with schema checks, database integrity verification, backup, and
  restoration safeguards.
- Added signed GitHub release APK support for future in-app updates.

> **Upgrade note:** version `0.12.6` changed the application ID to
> `com.nirmala.pixel5gims`, so users of the older package had to uninstall it
> once. Updates from `0.12.6` onward, including `1.0.5`, install normally.
