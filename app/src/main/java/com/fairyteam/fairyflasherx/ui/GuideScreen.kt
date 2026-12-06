package com.fairyteam.fairyflasherx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Complete step-by-step How to Use & Flashing Guide covering every option in Fairy Flasher X.
 */
@Composable
fun GuideScreen(back: () -> Unit) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("All", "Setup & OTG", "Boot Keys", "ADB Tools", "Fastboot", "Flashing ROMs", "Safety & Fix")

    PageScaffold("How to Use", "Step-by-step guide for every tool & ROM flash", back) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((idx, label) in tabs.withIndex()) {
                val active = filter == idx
                QuickChip(label, if (active) Blue else Muted, true) { filter = idx }
            }
        }

        // ---------------------------------------------------------------- 1. Setup & OTG
        if (filter == 0 || filter == 1) {
            GuideSectionHeader(Icons.Default.Usb, "1. First-Time Setup & USB OTG", Blue)

            GuideCard(
                title = "Connect Two Phones via USB OTG",
                subtitle = "No PC needed — this phone acts as the USB host",
                steps = listOf(
                    "Use a good USB-C to USB-C data cable or a USB OTG adapter + data cable (charge-only cables will not detect).",
                    "On Realme / Oppo / OnePlus / Vivo host phones, open Settings > Additional Settings > turn ON 'OTG Connection'.",
                    "Keep both phones charged above 50% (the app warns automatically if host battery drops below 20%).",
                    "Plug the cable in. When the 'Allow Fairy Flasher X to access USB device?' popup appears, tap OK.",
                    "Check Home > Device Status: ADB or Fastboot will turn green (Online) as soon as ready."
                )
            )

            GuideCard(
                title = "Prepare the Target Phone",
                subtitle = "Enable these settings before connecting",
                steps = listOf(
                    "Go to Target Phone Settings > About Phone > tap 'Build Number' (or MIUI/OS version) 7 times to unlock Developer Options.",
                    "Open Settings > Developer Options and turn ON 'USB Debugging' (needed for all ADB tools).",
                    "If you plan to flash ROMs / boot / recovery / GSI, also turn ON 'OEM Unlocking' and make sure the bootloader is unlocked.",
                    "First time plugging in ADB mode: unlock the target screen, tick 'Always allow from this computer' and tap Allow."
                )
            )
        }

        // ---------------------------------------------------------------- 2. Boot Keys
        if (filter == 0 || filter == 2) {
            GuideSectionHeader(Icons.Default.PhoneAndroid, "2. Boot Modes & Brand Key Combos", Teal)

            GlassCard(Modifier.fillMaxWidth()) {
                Text("Which Mode Do I Need?", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                GuideBullet("ADB Mode", "Target phone booted normally into Android with USB Debugging ON. Used for APK install, Debloat, Shell, Logcat, File Transfer.")
                GuideBullet("Fastboot (Bootloader)", "Low-level bootloader mode. Used for flashing boot/recovery/vbmeta/full Fastboot ROM scripts, erasing partitions, switching slots.")
                GuideBullet("FastbootD (Userspace)", "Special fastboot inside recovery. Needed for logical partitions inside `super` (system, product, vendor, GSI). Fairy Flasher X auto-switches when needed!")
                GuideBullet("Recovery / ADB Sideload", "Custom recovery (TWRP / OrangeFox / Lineage / PixelOS). Choose 'Apply update > Apply from ADB' for Sideload tab.")
            }

            GlassCard(Modifier.fillMaxWidth()) {
                Text("Key Combinations by Brand (Power Off First)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                GuideBrandRow("Xiaomi / Redmi / Poco", "Fastboot: Hold Power + Vol Down\nRecovery: Hold Power + Vol Up")
                HorizontalDivider(color = LocalFairy.current.divider)
                GuideBrandRow("OnePlus / Oppo / Realme", "Fastboot: Hold Power + Vol Up + Vol Down (or Power + Vol Down)\nRecovery: Hold Power + Vol Down")
                HorizontalDivider(color = LocalFairy.current.divider)
                GuideBrandRow("Google Pixel / Nothing", "Fastboot: Hold Power + Vol Down\nRecovery: From Fastboot, use Vol keys -> Recovery mode -> Power")
                HorizontalDivider(color = LocalFairy.current.divider)
                GuideBrandRow("Motorola", "Fastboot: Hold Power + Vol Down\nRecovery: Fastboot -> Vol keys -> Recovery mode -> Power")
                HorizontalDivider(color = LocalFairy.current.divider)
                GuideBrandRow("Samsung", "Download Mode (Odin): Hold Vol Up + Vol Down while plugging USB.\nNote: Samsung uses Odin (not Fastboot), so use ADB Tools & Sideload for Samsung.")
            }
        }

        // ---------------------------------------------------------------- 3. ADB Tools
        if (filter == 0 || filter == 3) {
            GuideSectionHeader(Icons.Default.Terminal, "3. ADB Tools — Every Option Explained", Blue)

            GuideCard(
                title = "Detect Device & Reboot",
                subtitle = "Verify connection and jump to any boot mode without hardware buttons",
                steps = listOf(
                    "Connect target phone via OTG with USB Debugging ON and tap 'Detect Device' to confirm model, Android version, and mode.",
                    "Tap 'Reboot' to restart straight into System, Recovery, Bootloader (Fastboot), FastbootD, or Sideload — super handy if volume buttons are broken."
                )
            )

            GuideCard(
                title = "Install APK / Split APK (.apk, .apks, .xapk, .apkm)",
                subtitle = "Install normal APKs and multi-APK bundles directly to target phone",
                steps = listOf(
                    "Tap 'Install APK / Split APK' and pick any .apk, .apks, .xapk, or .apkm file stored on your host phone.",
                    "For regular .apk files, the app pushes and runs `pm install -r` automatically.",
                    "For split bundles (.apks / .xapk / .apkm), the app automatically unpacks every split APK, creates an Android install session, installs all splits together, and cleans up temp files."
                )
            )

            GuideCard(
                title = "App Manager & Safe Debloater",
                subtitle = "Remove bloatware without root, freeze apps, restore system apps, or backup APKs",
                steps = listOf(
                    "Open 'App Manager & Debloater'. Choose a filter chip: User, System, Disabled, or All.",
                    "Search or scroll to any package name (or type it manually and tap 'Manage typed').",
                    "Tap a package to choose an action:",
                    "• Backup APK: pulls `base.apk` from the target phone and saves it to your host phone.",
                    "• Safe Debloat: runs `pm uninstall -k --user 0` — removes bloatware cleanly without root.",
                    "• Disable / Enable: freezes or unfreezes an app without uninstalling it.",
                    "• Restore uninstalled system app: brings back a previously debloated system app (`install-existing`).",
                    "• Full Uninstall: completely removes user apps and their data."
                )
            )

            GuideCard(
                title = "Shell Commands, Logcat & File Transfer",
                subtitle = "Run terminal commands, capture crash/bootloop logs, and push/pull files",
                steps = listOf(
                    "Shell Commands: type any ADB shell command (e.g. `getprop ro.product.device`, `dumpsys battery`, `wm density`) or tap saved history / preset chips, then tap Run.",
                    "Logcat & Crash Capture: tap 'Errors (*:E)' for red error logs, 'All Recent' for general logs, 'Crash + Boot' for bootloop crash + dmesg logs, or 'Clear' to reset the buffer. Use Copy, Share, or Save (.txt) to export.",
                    "File Transfer: enter destination folder (default `/sdcard/Download/`) and tap 'Choose file and push' to send a file, OR enter a remote path on the target phone and tap 'Choose destination and pull' to copy it back."
                )
            )
        }

        // ---------------------------------------------------------------- 4. Fastboot Tools
        if (filter == 0 || filter == 4) {
            GuideSectionHeader(Icons.Default.FlashOn, "4. Fastboot Tools — Every Option Explained", Pink)

            GuideCard(
                title = "Detect Fastboot & Partition Info",
                subtitle = "Inspect bootloader state, active slot, Anti-Rollback (ARB) and partitions",
                steps = listOf(
                    "Boot target phone into Fastboot (Bootloader) mode and connect via OTG.",
                    "Tap 'Detect Fastboot' to check Product codename, Unlocked status, active Slot (a/b), Anti-Rollback (ARB), and max download size.",
                    "Tap 'Partition Info' to list all partitions and their sizes. Tap any partition in the list to jump straight to ROM Flasher with that partition pre-filled!"
                )
            )

            GuideCard(
                title = "Dynamic Partitions (super) — FastbootD",
                subtitle = "Manage logical partitions inside super (commonly used for GSIs)",
                steps = listOf(
                    "Open 'Dynamic Partitions (super)'. If no logical partitions appear, tap 'FastbootD' first, wait for phone to enter FastbootD, then tap 'Reload'.",
                    "Tap 'Create New' to create a logical partition (e.g. `product_a`, size `0` or `512M` or `2G`).",
                    "Tap 'Resize' or 'Del' next to any logical partition (deleting `product_a`/`product_b` frees space inside `super` for larger GSIs).",
                    "Tap 'Cancel Snapshot' (`snapshot-update:cancel`) if a broken OTA update blocks flashing with a 'snapshot merge in progress' error."
                )
            )

            GuideCard(
                title = "Erase Partition, Set Active Slot & Console",
                subtitle = "Switch A/B slots, erase partitions, or send custom fastboot commands",
                steps = listOf(
                    "Erase Partition: type exact partition name (e.g. `userdata`, `cache`, `metadata`) and confirm. Never erase `efs`, `persist`, `modemst1/2`, or `bootloader`!",
                    "Set Active Slot: switch between Slot A and Slot B on A/B devices (very useful to boot back into your previous working OS after a bad flash!).",
                    "Console & Quick Actions: type any command like `getvar product`, `getvar anti`, or `oem device-info` (saved to history chips), or swipe Quick Actions for Reboot, Bootloader, Recovery, FastbootD, `getvar all`, Unlock/Lock BL, and Wipe Data."
                )
            )
        }

        // ---------------------------------------------------------------- 5. Flashing ROMs
        if (filter == 0 || filter == 5) {
            GuideSectionHeader(Icons.Default.Memory, "5. How to Flash ROMs — Step by Step", Teal)

            GuideCard(
                title = "Method A — Flash Single Image or Multi-Image ZIP (Image Tab)",
                subtitle = "Best for boot.img (Magisk/KernelSU), init_boot.img, recovery.img, vbmeta.img",
                steps = listOf(
                    "Boot target phone to Fastboot mode and connect with OTG.",
                    "Open ROM Flasher > Image tab > tap 'Select Image or ZIP' and choose your `.img` (or a fastboot `.zip` containing multiple images).",
                    "Optional (recommended): tap 'Verify SHA-256 / MD5' to check file integrity against the download page hash so you never flash a corrupt file.",
                    "Confirm the Partition name (auto-guessed from filename, or tap 'Select Partition' to pick from your device's real list).",
                    "Choose Flash Mode: Normal (recommended), Both slots (_a & _b), Slot A/B only, or 'Boot once' (tests a boot/recovery image safely without writing it!).",
                    "Flashing `vbmeta`? Turn ON 'Disable dm-verity' and 'Disable verification' — the app patches the AVB0 header in memory automatically!",
                    "Tap 'Start Flash' and do not unplug the cable until the log says 'OK - done'."
                )
            )

            GuideCard(
                title = "Method B — Flash Full Stock / Fastboot ROM (Script Tab)",
                subtitle = "Best for Xiaomi / Redmi / Poco / Fastboot ROM packages (.zip or flash_all.bat/.sh)",
                steps = listOf(
                    "Boot target phone into Fastboot mode and connect via OTG.",
                    "Open ROM Flasher > Script tab.",
                    "Easiest way: tap 'Select ROM .zip' and pick the Fastboot ROM `.zip` directly (no need to extract it!).",
                    "Or if already unpacked: tap 'Select script (.bat / .sh)' to choose `flash_all.bat` / `flash_all.sh`, then tap 'Select images folder' to pick the `images/` folder.",
                    "Check the Safety Guard banner: the app automatically checks your connected phone's codename and Anti-Rollback (ARB) against the script — STOP immediately if you see a red MISMATCH or ANTI-ROLLBACK warning!",
                    "Set switches: turn ON 'Keep my data' to skip wiping userdata (for updates), or OFF for a clean flash. Keep 'Skip bootloader lock / unlock' ON unless intentionally relocking stock ROM.",
                    "Tap 'Start Script Flash'. Watch the live checklist & MB/s + ETA bar. If any single step fails, you can tap Retry, Skip, or Abort cleanly."
                )
            )

            GuideCard(
                title = "Method C — One-Tap GSI Flash Wizard (GSI Tab)",
                subtitle = "Flash AOSP / LineageOS / PixelOS / EvolutionX GSIs without typing commands",
                steps = listOf(
                    "Unlock bootloader first, boot target phone to Fastboot or FastbootD, and connect via OTG.",
                    "Open ROM Flasher > GSI tab.",
                    "Tap 'Select GSI image (.img or .zip)' and pick your GSI system image (`.img` or zipped `.img`).",
                    "Recommended: tap 'Optional: Stock vbmeta.img' and select your phone's stock `vbmeta.img` — the app auto-patches `--disable-verity` and `--disable-verification`.",
                    "Keep 'Auto-switch to FastbootD', 'Delete product partition' (frees super space), and 'Wipe userdata & metadata' turned ON for a clean first boot.",
                    "Tap 'Start GSI Flash' and wait until every step in the checklist turns green."
                )
            )

            GuideCard(
                title = "Method D — Extract boot / init_boot from OTA (Payload Tab)",
                subtitle = "Extract & SHA-256 verify images from OnePlus / Pixel / Nothing / AOSP payload.bin",
                steps = listOf(
                    "Open ROM Flasher > Payload tab.",
                    "Tap 'Select OTA .zip or payload.bin' and choose a full OTA `.zip` (with uncompressed `payload.bin`) or a standalone `payload.bin` file.",
                    "Search for `boot`, `init_boot`, `vendor_boot`, `vbmeta`, or any partition (common root partitions appear at the top in blue).",
                    "Tap 'Save' to extract and save the `.img` to your phone (SHA-256 verified) so you can patch it with Magisk / KernelSU / APatch.",
                    "Or tap 'Flash' to extract, verify SHA-256, and flash that partition directly to a Fastboot-connected phone in one step!"
                )
            )

            GuideCard(
                title = "Method E — Flash Custom ROM via ADB Sideload (Sideload Tab)",
                subtitle = "Best for LineageOS, PixelOS, crDroid, and recovery-flashable OTA zips",
                steps = listOf(
                    "Boot target phone into its Custom Recovery (TWRP / OrangeFox / Lineage Recovery).",
                    "If switching ROMs, format data / factory reset inside recovery first.",
                    "In recovery, tap 'Apply update' > 'Apply from ADB' (or Advanced > ADB Sideload in TWRP).",
                    "Connect OTG cable, open ROM Flasher > Sideload tab, pick the ROM `.zip`, and tap 'Start Sideload'.",
                    "Wait until transfer finishes (A/B recoveries may pause a few minutes at 47% or 94% while merging — do not unplug!). Follow the on-screen recovery prompt to reboot."
                )
            )
        }

        // ---------------------------------------------------------------- 6. Safety & Troubleshooting
        if (filter == 0 || filter == 6) {
            GuideSectionHeader(Icons.Default.Security, "6. Safety Rules & Troubleshooting", Amber)

            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.WarningAmber, null, tint = Color(0xFFFF4D6D), modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Golden Rules — Never Brick Your Phone", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                Spacer(Modifier.height(8.dp))
                GuideBullet("Never unplug mid-flash", "Wait until the progress card closes and log shows 'OK - done'. Keep screen / app active; long flashes run a background notification + WakeLock, and if 'Liquid Dynamic Island' is enabled on Home, a frosted floating pill shows live partition, %, MB/s & ETA when you switch apps.")
                GuideBullet("Always verify device codename", "Never flash another model's ROM or `preloader` / `xbl` / `abl` images.")
                GuideBullet("Never lock bootloader on custom ROM", "Locking bootloader with a modified boot, recovery, or custom ROM will stop the phone from booting.")
                GuideBullet("Watch Anti-Rollback (ARB)", "On Xiaomi/Redmi/Poco, never downgrade to a ROM with a lower ARB index than your device.")
                GuideBullet("Never erase EFS / persist / modemst", "Erasing those partitions can permanently wipe your IMEI and Wi-Fi/network calibration.")
            }

            GuideCard(
                title = "Quick Troubleshooting & Bootloop Fixes",
                subtitle = "What to do if something goes wrong",
                steps = listOf(
                    "Device not detected over OTG: try flipping USB-C cable, use a real data cable (not charging cable), enable 'OTG Connection' in host Settings, and unlock target screen for ADB.",
                    "Stuck in bootloop after flashing boot/Magisk: reboot to Fastboot and flash your original stock `boot.img` (or `init_boot.img`), OR switch active slot (Fastboot > Set Active Slot A/B).",
                    "Bootloop after flashing GSI or custom boot: flash stock `vbmeta.img` with BOTH 'Disable dm-verity' and 'Disable verification' switches ON, and wipe userdata + metadata.",
                    "Need help diagnosing a crash or bootloop? Open ADB Tools > Logcat & Crash Capture > tap 'Crash + Boot' > Save or Share the `.txt` log."
                )
            )
        }

        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun GuideSectionHeader(icon: ImageVector, title: String, tint: Color) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(title, color = Ink, fontWeight = FontWeight.Black, fontSize = 16.sp)
    }
}

@Composable
private fun GuideCard(title: String, subtitle: String, steps: List<String>) {
    GlassCard(Modifier.fillMaxWidth()) {
        Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        if (subtitle.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, color = Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(10.dp))
        var num = 0
        for (line in steps) {
            val isSub = line.startsWith("• ")
            if (!isSub) num++
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.Top
            ) {
                if (isSub) {
                    Spacer(Modifier.width(28.dp))
                    Text(line, color = Ink, fontSize = 12.sp)
                } else {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Blue.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(num.toString(), color = Blue, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(line, color = Ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun GuideBullet(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("• $title", color = Blue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(body, color = Ink, fontSize = 12.sp, modifier = Modifier.padding(start = 10.dp, top = 2.dp))
    }
}

@Composable
private fun GuideBrandRow(brand: String, keys: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(brand, color = Blue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Spacer(Modifier.height(2.dp))
        Text(keys, color = Ink, fontSize = 12.sp)
    }
}
