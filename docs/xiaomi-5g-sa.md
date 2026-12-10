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
- **Re-attach (airplane mode, 10 s)**, root only, switches airplane mode on for ten seconds and off again so the modem registers with the new settings. Calls and data stop for that time. If it fails half way, the app turns airplane mode off again.
- For Telekom SIMs (26201, 26206) the report adds a note about how Telekom provides SA.

## Install

The release APKs linked at the top of the README are built from the upstream project and **do not contain these changes**. Build this branch (see [building](building.md)), or take the APKs from this repository's CI run, if Actions are enabled on your fork. The CI workflow uploads them as build artifacts.

- The **debug** APK is signed with a debug key and installs as `com.nirmala.pixel5gims.preview`, so it sits next to the upstream app and does not need it removed. Grant this package its own Superuser access in Magisk, KernelSU or APatch.
- The **release** APK is unsigned and cannot be installed until you sign it.

## Use it

1. Open the app, choose **Root** and approve Superuser.
2. On Home, check the **This phone** tile names your phone, then open **Setup** and read the checks.
3. Tap **Fix 5G on this device** and confirm.
4. Tap **Re-attach (airplane mode, 10 s)**, wait a few seconds, then tap **Check SA now**.
5. Read the **5G standalone (SA)** row and its details. The Telekom note appears there when the SIM or the network is a Telekom one.

### When something does not work: Copy diagnostics

On Home, **Copy diagnostics** builds a report and copies it. Paste it straight into the chat where you are asking for help, or use **Share diagnostics** to send it from the share sheet. It takes a few seconds; if root is installed it can take up to 20, because it also runs a **root test** and your root manager may show a prompt.

The root test is for the case where Root mode says it cannot create a shell. It runs `su` as an ordinary process, without the app's own root start-up, and says which of these it is:

- **su works** - root itself is fine; the app's own error is in the "Last root start-up error" line.
- **no su reachable** - the phone is not rooted, root is hidden, or the manager has not authorised the app yet. KernelSU and APatch hide `su` from apps that are not on their Superuser list: allow **Pixel IMS 5G Preview** there and try again.
- **su refused the app** - allow it in the manager's Superuser list.
- **no answer** - Magisk shows a prompt on screen. On Xiaomi and HyperOS allow **Display pop-up windows while running in the background** for the Magisk app, or allow the app in Magisk's Superuser tab first.

The report holds the phone and ROM, the SIM's carrier and PLMN, the live radio state (service state, data technology, NR state, IMS, reject cause, raw service state), the allowed-network-type masks, the carrier settings that decide 5G and VoNR, the last attempts to change them and which route each took, Shizuku and root status, the radio-related system properties and this app's own warnings and errors. Each part is read separately: one that cannot be read says why, and the rest is still there.

It does not read the phone number, IMSI, ICCID, IMEI, serial number, cell IDs or tracking areas. IP and MAC addresses and long numbers that arrive inside raw Android text are masked. Read it before you send it anyway: the carrier and operator names, the band and channel numbers and the time are in it.

### MIUI and HyperOS: settings after a restart

Root settings are saved and re-applied after a reboot by a boot receiver. MIUI and HyperOS can stop an app from starting after a boot. The Setup check **Settings after a restart** has an **Open Autostart settings** button for this. Allow Autostart for the app and set its battery saver to **No restrictions**. The app cannot read these switches, so the check stays "unknown" and never blocks anything.

## What this app cannot do

- **Change the modem's carrier profile.** A Qualcomm modem selects a per-carrier configuration (MBN or MCFG) from the SIM. That decides which 5G modes the modem allows on that operator, and it lives in modem files that this app does not touch. This is the Qualcomm counterpart of the Tensor `cfg.db`, and nothing here edits it.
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
| Airplane re-attach fails | Root is needed. The app restores airplane mode if the change fails half way |
| Root mode says it cannot create a shell | Tap **Copy diagnostics** and read the "Root test" part: it says whether `su` is missing, refusing the app or waiting on a prompt, and names the switch to change |
| Fix 5G says "could not be read back" | The carrier configuration answered with nothing, so the settings can be neither confirmed nor ruled out. Copy diagnostics shows how the change was sent and what Android said |

## Field-test checklist

Please record, for one run on the Xiaomi 12 with a Telekom SIM:

- [ ] Phone, ROM and version (for example HyperOS), Android version, and the Telekom tariff and whether 5G+ Ultra is booked.
- [ ] The **This phone** tile and the Setup checks before Fix 5G.
- [ ] The Fix 5G outcome lines, including "5G in the network-type policy".
- [ ] The **5G standalone (SA)** verdict before and after Fix 5G and a re-attach.
- [ ] Whether the verdict changes while a 5G+ Ultra application runs, and what it says afterwards.
- [ ] A saved **Field Test** report. Its "STANDALONE 5G (last sample)" section holds the verdict and findings.
- [ ] Whether the settings survive a reboot, with Autostart allowed.

Reports exclude phone number, IMSI and ICCID, but cell IDs and signal values can show an approximate location. Review a report before you share it.

## Verification status

Done in a Linux container, with no phone attached:

- 154 unit tests pass, with 1 test skipped. That skip was already in the suite. 37 of them are new: device detection (including the cupid case), the carrier profile lookup, the SA verdict rules, the radio-property filter and the Fix 5G planner on non-Tensor phones.
- `ktlintCheck`, `:app:assembleDebug` and `:app:assembleRelease` pass, which includes R8 and Android lint's fatal-severity checks. The root `ktlintCheck` has no app Kotlin sources, as [building](building.md) notes, so it says nothing about the formatting of the new files.
- Because the documented patched `android.jar` could not be fetched in that container, the build used a stand-in API jar made from Android 16 platform classes (Maven Central `org.robolectric:android-all`). It is a stand-in, not the jar the project's CI uses, so run the CI build as the real check.

**Not done:** running the app on a Xiaomi 12 or any Qualcomm phone, using a Telekom SIM, rendering the new Home and Fix 5G screens, or reading a real SA state. The SA rules are written from how Android reports NR and NSA state and from Telekom's public pages, and none of that has met real hardware yet.

## How it is built

| File | Role |
| --- | --- |
| `DeviceProfile.kt` | Detects Tensor Pixel, Xiaomi and Qualcomm or MediaTek modem families from `Build` fields |
| `CarrierProfile.kt` | Operator-specific guidance, so far Telekom Deutschland (26201, 26206) |
| `StandaloneReadiness.kt` | Pure rules that turn the live readings into the SA verdict, findings and next steps |
| `XiaomiSettings.kt` | Opens the MIUI and HyperOS Autostart and battery screens, with fallbacks |
| `RadioPropertyFilter.kt` | The read-only property filter for diagnostics, widened to Xiaomi ROM and Qualcomm IMS names |
| `FiveGFix.kt`, `FiveGFixViewModel.kt`, `components/FiveGFixCard.kt` | The Fix 5G plan, flow and Xiaomi card |

Tensor behaviour is unchanged: the Tensor device list, the modem patches and the Pixel report layout are the same as before.
