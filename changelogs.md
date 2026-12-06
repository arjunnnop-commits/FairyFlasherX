# Fairy Flasher X — Changelog (v1.1)

## New Features

### ROM Flashing & Extraction
- **One-Tap GSI Flash Wizard (`ROM Flasher → GSI`):** Automates the complete GSI workflow in a single flow with a live step checklist — switches to FastbootD automatically, deletes `product` to free space inside `super`, patches and flashes optional stock `vbmeta.img` (`--disable-verity` + `--disable-verification`), flashes `.img` or zipped `.img` GSIs to `system`, wipes `userdata` & `metadata`, and optionally reboots.
- **OTA `payload.bin` Extractor (`ROM Flasher → Payload`):** Pure-Kotlin Android A/B CrAU v2 `payload.bin` reader and extractor supporting standalone `payload.bin` files as well as uncompressed `payload.bin` entries inside full OTA `.zip` packages (RAW, ZERO, DISCARD, XZ, and BZip2 operations). Verifies SHA-256 checksums and lets you **Save** extracted images (such as `boot.img`, `init_boot.img`, `vendor_boot.img` for Magisk/KernelSU) or **Flash** directly in Fastboot.
- **In-Memory `vbmeta` AVB0 Patching:** Automatically patches AVB0 header flags (`--disable-verity` and `--disable-verification`) in memory without modifying original files on storage — available via toggle switches in the **Image** tab, automatically applied in the **GSI** tab, and automatically honored in `flash_all` scripts.
- **SHA-256 & MD5 File Hash Verifier:** Streaming file hash calculator with live progress and paste-to-compare match detection across Image, GSI, Payload, and Sideload tabs.
- **Pre-Flash Safety Guards:** Automatically parses expected device codename(s) and Anti-Rollback (`CURRENT_ANTI_VER`) values from `flash_all` scripts and warns before flashing if the connected device mismatches, plus a host low-battery warning when host charge is below 20% and not charging.

### Fastboot Tools
- **Dynamic Partition Manager (`super` / FastbootD):** Lists logical partitions inside `super`, auto-switches to FastbootD when needed, and supports creating, resizing, and deleting logical partitions as well as cancelling stuck OTA snapshots (`snapshot-update:cancel`).
- **Command History & Quick Presets:** Saves recent Fastboot console commands persistently alongside one-tap preset chips (`getvar current-slot`, `getvar anti`, `oem device-info`, `snapshot-update cancel`).

### ADB Tools
- **App Manager & Safe Debloater:** Browse installed packages by `User`, `System`, `Disabled`, or `All`, search or enter any package name, and perform rootless safe debloat (`pm uninstall -k --user 0`), disable/freeze, enable/unfreeze, restore uninstalled system apps (`cmd package install-existing`), pull/backup `base.apk`, or full uninstall for user apps.
- **Split APK Bundle Installer:** Supports standard `.apk` files as well as multi-APK `.apks`, `.xapk`, and `.apkm` bundles via automatic Android install sessions (`pm install-create`, `install-write`, `install-commit`) with automatic temp cleanup.
- **Logcat & Crash Capture:** Capture `Errors (*:E)`, `All Recent`, or `Crash + Boot` (`logcat -b crash` + `dmesg`) logs and clear the logcat buffer, with Copy, Share, and Save (`.txt`) export.
- **ADB Shell History & Presets:** Saves recent ADB shell commands persistently with quick preset chips.

### Usability, Reliability & Visuals
- **Built-in "How to Use & Flashing Guide":** Interactive, category-filterable step-by-step guide covering USB OTG setup, brand-wise Boot Mode key combinations, every ADB and Fastboot tool, all 5 ROM flashing modes, safety rules, and bootloop troubleshooting (accessible from Home, Device Manager, and About).
- **Live Transfer Speed (MB/s) & ETA Meter:** Displays smoothed transfer throughput and estimated time remaining across flashes, sideloads, extractions, file transfers, and hash verification.
- **Native Flashing Dynamic Island & Live Updates:** Automatically syncs live flashing progress with your phone's built-in Dynamic Island using pure non-music progress APIs — Android 16+ (API 36) `Notification.ProgressStyle` Live Updates (with a lightning-bolt tracker icon, promoted ongoing status chip, and progress bar for Pixel, One UI 8 Now Bar, OxygenOS 16 Live Alerts, and ColorOS 16 Fluid Cloud) and Xiaomi HyperOS Super Island (`miui.focus.param` circular progress ring + expanded progress bar card), with a clean silent progress notification fallback on Android 8–15. Dynamically displays the exact active partition being flashed (e.g., `Flashing system`, `Flashing boot`, `Flashing super` without unwanted `_a`/`_b` display suffixes), live `%`, MB/s speed, ETA, flashing emblem badge, and a working Stop action across Image, Script, GSI, Payload, and Sideload operations.
- **Background Flash Protection:** Partial CPU WakeLock and persistent progress notification (with a working Stop action) to keep long transfers (`super.img`, full ROM scripts, GSI flashes, sideloads, and payload extractions) alive safely.
- **Log Export & Sharing:** Copy, Share, or Save full console logs as `.txt` with device metadata headers.
- **Structured App Icon & Animated Emblem:** Updated adaptive and legacy launcher icons featuring the centered golden-rimmed portrait medallion and obsidian-gold heraldic shield crest with the winged-shield emblem, paired with a matching centered draw animation on app open and on the About screen (tap to replay).

---

## Bug Fixes & Stability Improvements

### USB OTG & Transfer Layer
- **Prevented Duplicate USB Writes:** Fixed `UsbLink.write` retry handling when `bulkTransfer` returns `< 0` to avoid writing corrupted/duplicate chunks to the target device.
- **Faster & Safer USB I/O:** Increased Android 9+ USB write chunk size to 256 KB, clamped read transfer timeouts safely, and made pause waits immediately interruptible via `CancelToken.sleep`.

### Fastboot & Sparse Flashing
- **Raw Firmware Protection:** Stopped wrapping small raw firmware images (e.g., `preloader.bin`, `boot.img`, `xbl.elf`, `abl.elf`, `vbmeta.img`) in sparse headers on USB retry; they are always sent verbatim as raw binaries.
- **Automatic FastbootD Switching:** Added `ensureFastbootdFor` so flashing logical partitions inside `super` automatically reboots from bootloader to FastbootD when required.
- **Protocol Hardening:** Stripped NUL-padded bootloader replies, raised command/reply buffers to 4096 bytes, added bare-hex `max-download-size` parsing, validated `bootImage` against `max-download-size`, normalized `--slot=other` / `--slot=_a` arguments, and improved interrupted-download resync and retry progress accuracy.
- **Sparse Parser Hardening:** Tightened header/chunk size bounds checks and safely skipped zero-block chunks.

### Script Engine & ZIP / I/O Handling
- **Script Parsing Fixes:** Expanded script variables prior to command filtering, unwrapped `then` and `if exist` wrapper clauses, and added full support for `--set-active <slot>` and `wipe-super` (`update-super:<name>:wipe`).
- **ZIP Integrity & Leak Fixes:** Added CRC32 and uncompressed size verification for deflated entries, rejected encrypted ZIP entries cleanly, validated EOCD comment length and ZIP64 bounds, ensured `Inflater.end()` always runs in `finally`, and fixed file descriptor leaks on error in `UriImageSource` and payload/GSI archive opening.
- **Partition Guessing Cleanup:** Removed `.tar` and duplicate names from `PartitionGuess.COMMON`.

### ADB Sideload
- **Accurate Progress & Merge Tolerance:** Switched sideload progress to track unique served 64 KiB blocks (`BitSet`), added a 95%+ served-blocks guard against premature EOF disconnects, and raised block-request read timeout to 10 minutes to handle long A/B `update_engine` verification/merge pauses.

### App Lifecycle & UI Stability
- **Fixed Foreground Service Crash Race:** Replaced eager `startForegroundService()` calls with safe foreground-only `startService()` promotion guarded by active state and a local WakeLock fallback, and limited background service usage to long-running transfers — eliminating `ForegroundServiceDidNotStartInTimeException` crashes on quick or disconnected operations.
- **Main-Thread Compose State Safety:** Routed all background I/O log, progress, device info, partition, package, logcat, and step checklist updates onto the main thread to prevent Compose snapshot race conditions.
- **Crash-Proof Pickers, Dialogs & Sharing:** Wrapped all system file/folder picker launches (`OpenDocument`, `CreateDocument`, `OpenDocumentTree`) with safe error handling, truncated oversized share payloads to avoid Binder `TransactionTooLargeException`, switched logcat and shell output views to line-by-line lazy lists, and made dialog layouts cleanly scrollable across all screen sizes.
