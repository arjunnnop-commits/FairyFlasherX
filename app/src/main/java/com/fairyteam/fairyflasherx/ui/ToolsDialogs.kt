package com.fairyteam.fairyflasherx.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fairyteam.fairyflasherx.FlasherViewModel
import com.fairyteam.fairyflasherx.formatSize
import com.fairyteam.fairyflasherx.io.PayloadPartition

/** Safely launches a system document picker without crashing on restricted OEM ROMs. */
fun <T> ManagedActivityResultLauncher<T, *>.safeLaunch(input: T, onError: (String) -> Unit) {
    try {
        launch(input)
    } catch (e: Throwable) {
        onError("Could not open file picker: " + (e.message ?: e.javaClass.simpleName))
    }
}

fun shareText(ctx: android.content.Context, title: String, text: String) {
    try {
        // Keep well under Android's 1 MB Binder IPC limit to avoid TransactionTooLargeException.
        val safe = if (text.length > 180_000) "... (truncated)\n" + text.takeLast(180_000) else text
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, safe)
        }
        val chooser = Intent.createChooser(i, title)
        if (ctx !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(chooser)
    } catch (_: Throwable) {
        // no share handler installed
    }
}

// ===================================================================== SHA-256 / MD5 Hash Verifier

@Composable
fun HashVerifierDialog(vm: FlasherViewModel) {
    val clipboard = LocalClipboardManager.current
    val hashes = vm.fileHashes
    var expected by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { vm.showHashDialog = false },
        title = { Text("File Hash Verification", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(vm.hashFileName, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (hashes == null) {
                    Text("Calculating...", color = Muted, fontSize = 12.sp)
                } else {
                    Text("Size: " + formatSize(hashes.size), color = Muted, fontSize = 11.sp)
                    HashBlock("SHA-256", hashes.sha256) { clipboard.setText(AnnotatedString(hashes.sha256)) }
                    HashBlock("MD5", hashes.md5) { clipboard.setText(AnnotatedString(hashes.md5)) }
                    FairyField(expected, { expected = it }, "Paste expected SHA-256 or MD5 to compare")
                    val match = hashes.matches(expected)
                    if (match != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (match) Icons.Default.CheckCircle else Icons.Default.Error,
                                null,
                                tint = if (match) Green else Color(0xFFFF4D6D),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (match) "HASH MATCHES! File is intact." else "MISMATCH! File may be corrupt — do not flash.",
                                color = if (match) Green else Color(0xFFFF4D6D),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.showHashDialog = false }) { Text("Close", color = Blue, fontWeight = FontWeight.Bold) } }
    )
}

@Composable
private fun HashBlock(label: String, value: String, onCopy: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(LocalFairy.current.surface)
            .clickable(onClick = onCopy)
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Blue, fontWeight = FontWeight.Bold, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text("Tap to copy", color = Muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(2.dp))
        Text(value, color = Ink, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
    }
}

// ===================================================================== Wireless ADB (TCP)

@Composable
fun WirelessAdbDialog(vm: FlasherViewModel, onClose: () -> Unit) {
    var ep by rememberSaveable { mutableStateOf(vm.wirelessEndpoint.ifEmpty { "192.168.1." }) }
    LaunchedEffect(vm.wirelessEndpoint) {
        if (vm.wirelessEndpoint.isNotBlank()) ep = vm.wirelessEndpoint
    }
    val lastLine = vm.logLines.lastOrNull().orEmpty()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Wireless ADB (Wi-Fi)", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    if (vm.wirelessConnected) "Connected wirelessly to ${vm.wirelessEndpoint}. All ADB tools will use Wi-Fi when OTG is unplugged."
                    else "Connect to a phone running ADB over TCP (port 5555 or custom ROM 'ADB over network').",
                    color = if (vm.wirelessConnected) Green else Muted,
                    fontSize = 12.sp
                )
                FairyField(ep, { ep = it }, "IP:Port (e.g. 192.168.1.25:5555)")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickChip("Connect", Blue, !vm.busy && ep.isNotBlank()) { vm.adbConnectWireless(ep) }
                    if (vm.wirelessConnected) {
                        QuickChip("Disconnect", Color(0xFFFF4D6D), true) { vm.adbDisconnectWireless() }
                    }
                }
                HorizontalDivider(color = LocalFairy.current.divider)
                Text("No PC? Enable Wi-Fi ADB via OTG:", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text(
                    "Plug the phone once with OTG, tap below to run tcpip:5555 and auto-detect its Wi-Fi IP, then unplug OTG and tap Connect.",
                    color = Muted, fontSize = 11.sp
                )
                QuickChip("Enable TCP/IP 5555 (via OTG)", Teal, !vm.busy) { vm.adbEnableTcpip() }
                if (lastLine.startsWith("ERROR") || lastLine.startsWith("OK") || lastLine.startsWith("Wireless") || lastLine.startsWith("Target Wi-Fi")) {
                    Text(
                        lastLine,
                        color = if (lastLine.startsWith("ERROR")) Color(0xFFFF4D6D) else Green,
                        fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = Blue, fontWeight = FontWeight.Bold) } }
    )
}

// ===================================================================== App Manager, Debloater & APK Backup

@Composable
fun AppManagerDialog(vm: FlasherViewModel, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedPkg by rememberSaveable { mutableStateOf("") }
    var confirmAction by rememberSaveable { mutableStateOf("") }

    // Use application/octet-stream so CreateDocument works reliably across MIUI/HyperOS/stock pickers.
    val saveApk = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && selectedPkg.isNotBlank()) {
            vm.adbBackupApk(selectedPkg, uri)
            selectedPkg = ""
        }
    }

    LaunchedEffect(Unit) {
        if (vm.packages.isEmpty() && vm.hasAdbDevice() && !vm.busy) {
            vm.adbListPackages(vm.packageFilter)
        }
    }

    val list = remember(vm.packages, query) {
        val q = query.trim()
        if (q.isEmpty()) vm.packages else vm.packages.filter { it.contains(q, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("App Manager & Debloater", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((key, label) in listOf("user" to "User", "system" to "System", "disabled" to "Disabled", "all" to "All")) {
                        val active = vm.packageFilter == key
                        QuickChip(label, if (active) Blue else Muted, !vm.busy) { vm.adbListPackages(key) }
                    }
                }
                FairyField(query, { query = it }, "Search or type package name")
                if (vm.packages.isEmpty()) {
                    Text(
                        when {
                            vm.busy -> "Loading apps..."
                            !vm.hasAdbDevice() -> "No ADB device connected. Connect via USB OTG or Wireless ADB, then tap a filter above."
                            else -> "No apps listed yet. Tap User / System / Disabled / All above."
                        },
                        color = Muted,
                        fontSize = 12.sp
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                        items(list) { p ->
                            Text(
                                p, color = Ink, fontSize = 13.sp,
                                modifier = Modifier.fillMaxWidth().clickable { selectedPkg = p }.padding(vertical = 9.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (query.isNotBlank()) selectedPkg = query.trim() }) {
                Text("Manage typed", color = Blue, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close", color = Muted) } }
    )

    if (selectedPkg.isNotBlank() && confirmAction.isEmpty()) {
        AlertDialog(
            onDismissRequest = { selectedPkg = "" },
            title = { Text(selectedPkg, color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    RebootChoice("Backup APK (pull base.apk)") {
                        saveApk.safeLaunch("$selectedPkg.apk") { vm.addLog(it) }
                    }
                    RebootChoice("Safe Debloat (uninstall for user 0)") { confirmAction = "debloat" }
                    RebootChoice("Disable app (freeze)") { vm.adbSetPackageEnabled(selectedPkg, false); selectedPkg = "" }
                    RebootChoice("Enable app (unfreeze)") { vm.adbSetPackageEnabled(selectedPkg, true); selectedPkg = "" }
                    RebootChoice("Restore uninstalled system app") { vm.adbRestorePackage(selectedPkg); selectedPkg = "" }
                    RebootChoice("Full Uninstall (user apps)") { confirmAction = "uninstall" }
                }
            },
            confirmButton = { TextButton(onClick = { selectedPkg = "" }) { Text("Cancel", color = Muted) } }
        )
    }

    if (confirmAction == "debloat" && selectedPkg.isNotBlank()) {
        ConfirmDialog(
            "Debloat $selectedPkg?",
            "Runs `pm uninstall -k --user 0 $selectedPkg`. Safe without root and reversible via Restore, unless you remove a core Android system component.",
            "Debloat",
            onDismiss = { confirmAction = ""; selectedPkg = "" },
            onConfirm = { vm.adbDebloat(selectedPkg) }
        )
    }
    if (confirmAction == "uninstall" && selectedPkg.isNotBlank()) {
        ConfirmDialog(
            "Uninstall $selectedPkg?",
            "Completely removes $selectedPkg and its data from the device.",
            "Uninstall",
            onDismiss = { confirmAction = ""; selectedPkg = "" },
            onConfirm = { vm.adbUninstall(selectedPkg) }
        )
    }
}

// ===================================================================== Logcat & Crash Capture

@Composable
fun LogcatDialog(vm: FlasherViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val saveLogcat = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) vm.exportTextToUri(vm.logcatOutput, uri, "logcat")
    }
    val logLines = remember(vm.logcatOutput) {
        if (vm.logcatOutput.isEmpty()) emptyList() else vm.logcatOutput.lines()
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Logcat & Crash Capture", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QuickChip("Errors (*:E)", Color(0xFFFF4D6D), !vm.busy) { vm.adbCaptureLogcat("errors") }
                    QuickChip("All Recent", Blue, !vm.busy) { vm.adbCaptureLogcat("all") }
                    QuickChip("Crash + Boot", Amber, !vm.busy) { vm.adbCaptureLogcat("boot") }
                    QuickChip("Clear", Muted, !vm.busy) { vm.adbCaptureLogcat("clear") }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0B0B0F))
                        .padding(10.dp)
                ) {
                    if (logLines.isEmpty()) {
                        Text(
                            if (vm.hasAdbDevice()) "Tap 'Errors (*:E)' or 'Crash + Boot' to capture bootloop / crash logs from the phone."
                            else "No ADB device connected. Connect via USB OTG or Wireless ADB, then tap a capture button above.",
                            color = Color(0xFFCBD3F0), fontFamily = FontFamily.Monospace, fontSize = 10.sp
                        )
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(logLines) { line ->
                                Text(
                                    line,
                                    color = Color(0xFFCBD3F0),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = Blue, fontWeight = FontWeight.Bold) } },
        dismissButton = {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(enabled = vm.logcatOutput.isNotBlank(), onClick = {
                    clipboard.setText(AnnotatedString(vm.logcatOutput))
                }) { Text("Copy", color = Muted) }
                TextButton(enabled = vm.logcatOutput.isNotBlank(), onClick = {
                    shareText(ctx, "Fairy Flasher X Logcat", vm.logcatOutput)
                }) { Text("Share", color = Muted) }
                TextButton(enabled = vm.logcatOutput.isNotBlank(), onClick = {
                    saveLogcat.safeLaunch("fairy_logcat.txt") { vm.addLog(it) }
                }) { Text("Save", color = Blue) }
            }
        }
    )
}

// ===================================================================== Dynamic Partition Manager (FastbootD)

@Composable
fun DynamicPartitionsDialog(vm: FlasherViewModel, onClose: () -> Unit) {
    var mode by remember { mutableStateOf("") } // "", "create", "resize:<name>", "delete:<name>"
    var nameInput by remember { mutableStateOf("") }
    var sizeInput by remember { mutableStateOf("0") }

    LaunchedEffect(Unit) {
        if (vm.partitions.isEmpty() && vm.hasFastbootDevice() && !vm.busy) {
            vm.loadPartitions(false)
        }
    }

    val logical = remember(vm.partitions) {
        vm.partitions.filter { it.type.contains("logical", ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Dynamic Partitions (super)", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Manage logical partitions inside super. Automatically switches to FastbootD if needed.",
                    color = Muted, fontSize = 11.sp
                )
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QuickChip("Reload", Blue, !vm.busy) { vm.loadPartitions(false) }
                    QuickChip("Create New", Green, !vm.busy) { nameInput = ""; sizeInput = "0"; mode = "create" }
                    QuickChip("FastbootD", Teal, !vm.busy) { vm.fbReboot("fastboot") }
                    QuickChip("Cancel Snapshot", Amber, !vm.busy) { vm.fbSnapshotCancel() }
                }
                if (logical.isEmpty()) {
                    Text(
                        when {
                            vm.partitionsLoading -> "Reading partitions..."
                            !vm.hasFastbootDevice() -> "No Fastboot device connected. Boot target phone into Fastboot or FastbootD via USB OTG."
                            else -> "No logical partitions listed yet. Boot to FastbootD and tap Reload."
                        },
                        color = Muted, fontSize = 12.sp
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                        items(logical) { p ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text(p.size, color = Muted, fontSize = 11.sp)
                                }
                                TextButton(onClick = { nameInput = p.name; sizeInput = "0"; mode = "resize:${p.name}" }) {
                                    Text("Resize", color = Blue, fontSize = 12.sp)
                                }
                                TextButton(onClick = { mode = "delete:${p.name}" }) {
                                    Text("Del", color = Color(0xFFFF4D6D), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = Blue, fontWeight = FontWeight.Bold) } }
    )

    if (mode == "create" || mode.startsWith("resize:")) {
        val isCreate = mode == "create"
        val target = if (isCreate) nameInput else mode.removePrefix("resize:")
        AlertDialog(
            onDismissRequest = { mode = "" },
            title = { Text(if (isCreate) "Create logical partition" else "Resize $target", color = Ink, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isCreate) FairyField(nameInput, { nameInput = it }, "Partition name (e.g. product_a)")
                    FairyField(sizeInput, { sizeInput = it }, "Size (e.g. 0, 512M, 2G, or bytes)")
                    Text("Tip: append M for MB or G for GB (0 = empty).", color = Muted, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val bytes = parseHumanSize(sizeInput)
                    if (bytes != null && bytes >= 0L && target.isNotBlank()) {
                        if (isCreate) vm.fbCreateLogical(target, bytes) else vm.fbResizeLogical(target, bytes)
                        mode = ""
                    }
                }) { Text(if (isCreate) "Create" else "Resize", color = Blue, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { mode = "" }) { Text("Cancel", color = Muted) } }
        )
    }

    if (mode.startsWith("delete:")) {
        val part = mode.removePrefix("delete:")
        ConfirmDialog(
            "Delete $part?",
            "Runs `delete-logical-partition:$part` inside super. Commonly used to free space for GSIs.",
            "Delete",
            onDismiss = { mode = "" },
            onConfirm = { vm.fbDeleteLogical(part) }
        )
    }
}

private fun parseHumanSize(raw: String): Long? {
    val s = raw.trim().uppercase()
    if (s.isEmpty() || s.startsWith("-")) return null
    val bytes = when {
        s.endsWith("G") || s.endsWith("GB") -> s.removeSuffix("GB").removeSuffix("G").trim().toDoubleOrNull()?.let { (it * 1024L * 1024L * 1024L).toLong() }
        s.endsWith("M") || s.endsWith("MB") -> s.removeSuffix("MB").removeSuffix("M").trim().toDoubleOrNull()?.let { (it * 1024L * 1024L).toLong() }
        s.endsWith("K") || s.endsWith("KB") -> s.removeSuffix("KB").removeSuffix("K").trim().toDoubleOrNull()?.let { (it * 1024L).toLong() }
        else -> s.toLongOrNull()
    }
    return bytes?.takeIf { it >= 0L }
}

// ===================================================================== Brand-wise Boot Mode & OTG Guide

@Composable
fun BootGuideDialog(onClose: () -> Unit) {
    val guides = remember {
        listOf(
            "Xiaomi / Redmi / Poco" to "Fastboot: Power + Vol Down\nRecovery: Power + Vol Up",
            "OnePlus / Oppo / Realme" to "Fastboot: Power + Vol Up + Vol Down (or Vol Down)\nRecovery: Power + Vol Down\nTip: Enable 'OTG Connection' in Settings on host phone!",
            "Google Pixel / Nothing" to "Fastboot: Power + Vol Down\nRecovery: Enter Fastboot -> select 'Recovery mode'",
            "Motorola" to "Fastboot: Power + Vol Down\nRecovery: Fastboot -> Vol keys to 'Recovery mode' -> Power",
            "Samsung" to "Download Mode (Odin): Hold Vol Up + Vol Down while plugging USB\nNote: Samsung phones use Odin protocol, not Fastboot (ADB & Sideload still work!).",
            "OTG Troubleshooting" to "• Use a good USB-C to C or OTG adapter (some charging cables have no data wires).\n• On Realme/Oppo/OnePlus/Vivo host phones, enable 'OTG Connection' in Settings.\n• For ADB, unlock target screen and tap 'Always allow USB debugging'."
        )
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Boot Mode & OTG Guide", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for ((brand, tip) in guides) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(LocalFairy.current.surface)
                            .padding(10.dp)
                    ) {
                        Text(brand, color = Blue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Spacer(Modifier.height(3.dp))
                        Text(tip, color = Ink, fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Got it", color = Blue, fontWeight = FontWeight.Bold) } }
    )
}

// ===================================================================== One-Tap GSI Flash Wizard Tab

@Composable
fun GsiTab(vm: FlasherViewModel) {
    var confirm by remember { mutableStateOf(false) }
    val pickGsi = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pickGsiImage(uri)
    }
    val pickVbmeta = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pickGsiVbmeta(uri)
    }

    GlassCard(Modifier.fillMaxWidth()) {
        Text("One-Tap GSI Flash Wizard", color = Ink, fontWeight = FontWeight.Bold)
        Text(
            "Automates the full GSI flow: FastbootD -> free space (delete product) -> patch & flash vbmeta -> flash system GSI -> wipe data.",
            color = Muted, fontSize = 12.sp
        )
        Spacer(Modifier.height(12.dp))
        SelectRow(
            Icons.Default.Folder, "Select GSI image (.img or .zip)",
            vm.gsiImageName.ifEmpty { "Pick your AOSP / Lineage / PixelOS GSI image" }
        ) { pickGsi.safeLaunch(arrayOf("*/*")) { vm.addLog(it) } }
        if (vm.gsiImageUri != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(enabled = !vm.busy, onClick = { vm.gsiImageUri?.let { vm.computeHash(it) } }) {
                    Icon(Icons.Default.Tag, null, tint = Blue, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Verify SHA-256 / MD5", color = Blue, fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SelectRow(
            Icons.Default.Security, "Optional: Stock vbmeta.img",
            vm.gsiVbmetaName.ifEmpty { "Auto-patches --disable-verity & --disable-verification" }
        ) { pickVbmeta.safeLaunch(arrayOf("*/*")) { vm.addLog(it) } }
        if (vm.gsiVbmetaUri != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { vm.clearGsiVbmeta() }) { Text("Remove vbmeta", color = Muted, fontSize = 12.sp) }
            }
        }
    }

    GlassCard(Modifier.fillMaxWidth()) {
        SwitchRow("Auto-switch to FastbootD", "Required for logical system partition inside super", vm.gsiAutoFastbootd) { vm.gsiAutoFastbootd = it }
        Spacer(Modifier.height(8.dp))
        SwitchRow("Delete product partition", "Frees space inside super so large GSIs fit", vm.gsiDeleteProduct) { vm.gsiDeleteProduct = it }
        Spacer(Modifier.height(8.dp))
        SwitchRow("Wipe userdata & metadata", "Recommended for clean first boot on a new GSI", vm.gsiWipeData) { vm.gsiWipeData = it }
        Spacer(Modifier.height(8.dp))
        SwitchRow("Reboot to system after flash", "Automatically boot once finished", vm.gsiRebootAfter) { vm.gsiRebootAfter = it }
    }

    if (vm.stepStates.isNotEmpty()) StepChecklist(vm)

    WarningCard("Unlocked bootloader required. Connect in Fastboot or FastbootD mode before starting.")
    PrimaryButton("Start GSI Flash", enabled = !vm.busy && vm.gsiImageUri != null) { confirm = true }

    if (confirm) {
        val batt = vm.lowBatteryWarning()
        val msg = buildString {
            append("This will flash ${vm.gsiImageName} to system")
            if (vm.gsiVbmetaUri != null) append(", patch & flash vbmeta")
            if (vm.gsiDeleteProduct) append(", delete the product logical partition")
            if (vm.gsiWipeData) append(", and wipe userdata/metadata")
            append(".")
            if (batt != null) append("\n\nWARNING: $batt")
            append("\n\nDo not unplug the cable. Continue?")
        }
        ConfirmDialog(
            "Start GSI Flash Wizard?", msg, "Flash GSI",
            onDismiss = { confirm = false },
            onConfirm = { vm.startGsiFlash() }
        )
    }
}

// ===================================================================== OTA payload.bin Extractor Tab

@Composable
fun PayloadTab(vm: FlasherViewModel) {
    var query by remember { mutableStateOf("") }
    var pendingSaveName by rememberSaveable { mutableStateOf("") }
    var pendingFlash by remember { mutableStateOf<PayloadPartition?>(null) }

    val pickPayload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pickPayload(uri)
    }
    val saveImg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val name = pendingSaveName
        pendingSaveName = ""
        if (uri != null && name.isNotEmpty()) {
            val part = vm.payloadManifest?.partitions?.firstOrNull { it.name == name }
            if (part != null) vm.extractPayloadPartition(part, uri)
        }
    }

    val manifest = vm.payloadManifest

    GlassCard(Modifier.fillMaxWidth()) {
        Text("OTA payload.bin Extractor", color = Ink, fontWeight = FontWeight.Bold)
        Text(
            "Extract boot.img, init_boot.img, vendor_boot.img (for Magisk / KernelSU) or any partition straight from a full OTA .zip or payload.bin — no PC needed, SHA-256 verified.",
            color = Muted, fontSize = 12.sp
        )
        Spacer(Modifier.height(12.dp))
        SelectRow(
            Icons.Default.FolderZip, "Select OTA .zip or payload.bin",
            if (vm.payloadName.isEmpty()) "Pick full OTA zip (OnePlus, Pixel, Nothing, AOSP) or payload.bin"
            else vm.payloadName + (if (manifest != null) "  (${manifest.partitions.size} partitions)" else "")
        ) { pickPayload.safeLaunch(arrayOf("*/*")) { vm.addLog(it) } }
        if (vm.payloadUri != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = !vm.busy, onClick = { vm.payloadUri?.let { vm.computeHash(it) } }) {
                    Text("Verify SHA-256", color = Blue, fontSize = 12.sp)
                }
                TextButton(onClick = { vm.clearPayload() }) { Text("Clear", color = Muted, fontSize = 12.sp) }
            }
        }
    }

    if (manifest != null) {
        val priority = setOf("boot", "init_boot", "vendor_boot", "recovery", "vbmeta", "dtbo")
        val filtered = manifest.partitions
            .filter { it.name.contains(query.trim(), ignoreCase = true) }
            .sortedWith(compareBy({ if (it.name in priority) 0 else 1 }, { it.name }))

        GlassCard(Modifier.fillMaxWidth()) {
            FairyField(query, { query = it }, "Search partition (e.g. init_boot, boot, vbmeta)")
            Spacer(Modifier.height(8.dp))
            for (part in filtered.take(100)) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            part.name + ".img",
                            color = if (part.name in priority) Blue else Ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(formatSize(part.size), color = Muted, fontSize = 11.sp)
                    }
                    TextButton(enabled = !vm.busy, onClick = {
                        pendingSaveName = part.name
                        saveImg.safeLaunch("${part.name}.img") { vm.addLog(it) }
                    }) {
                        Icon(Icons.Default.Download, null, tint = Teal, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Save", color = Teal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    TextButton(enabled = !vm.busy, onClick = { pendingFlash = part }) {
                        Icon(Icons.Default.FlashOn, null, tint = Pink, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Flash", color = Pink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    val flashPart = pendingFlash
    if (flashPart != null) {
        ConfirmDialog(
            "Extract & flash ${flashPart.name}?",
            "Extracts ${flashPart.name}.img (${formatSize(flashPart.size)}), verifies SHA-256, and flashes it to ${flashPart.name} on the connected Fastboot device.",
            "Flash",
            onDismiss = { pendingFlash = null },
            onConfirm = { vm.flashPayloadPartition(flashPart) }
        )
    }
}
