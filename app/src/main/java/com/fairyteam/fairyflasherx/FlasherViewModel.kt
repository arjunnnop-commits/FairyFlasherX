package com.fairyteam.fairyflasherx

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fairyteam.fairyflasherx.adb.AdbConnection
import com.fairyteam.fairyflasherx.adb.AdbKeys
import com.fairyteam.fairyflasherx.adb.AdbTransport
import com.fairyteam.fairyflasherx.adb.TcpAdbTransport
import com.fairyteam.fairyflasherx.adb.UsbAdbTransport
import com.fairyteam.fairyflasherx.fastboot.FastbootClient
import com.fairyteam.fairyflasherx.fastboot.FastbootException
import com.fairyteam.fairyflasherx.fastboot.FastbootFlasher
import com.fairyteam.fairyflasherx.io.FileHashes
import com.fairyteam.fairyflasherx.io.HashUtil
import com.fairyteam.fairyflasherx.io.ImageSource
import com.fairyteam.fairyflasherx.io.PartitionGuess
import com.fairyteam.fairyflasherx.io.PayloadExtractor
import com.fairyteam.fairyflasherx.io.PayloadManifest
import com.fairyteam.fairyflasherx.io.PayloadPartition
import com.fairyteam.fairyflasherx.io.TempFileImageSource
import com.fairyteam.fairyflasherx.io.ZipEntryRef
import com.fairyteam.fairyflasherx.io.ZipSupport
import com.fairyteam.fairyflasherx.io.TreeFile
import com.fairyteam.fairyflasherx.io.TreeIndex
import com.fairyteam.fairyflasherx.io.UriImageSource
import com.fairyteam.fairyflasherx.io.VbmetaPatchImageSource
import com.fairyteam.fairyflasherx.script.FbFlash
import com.fairyteam.fairyflasherx.script.FbReboot
import com.fairyteam.fairyflasherx.script.FlashScriptParser
import com.fairyteam.fairyflasherx.script.PlanItem
import com.fairyteam.fairyflasherx.script.ScriptExecutor
import com.fairyteam.fairyflasherx.script.ScriptGuards
import com.fairyteam.fairyflasherx.script.ScriptHost
import com.fairyteam.fairyflasherx.script.ScriptStep
import com.fairyteam.fairyflasherx.script.SkippedStep
import com.fairyteam.fairyflasherx.script.describeStep
import com.fairyteam.fairyflasherx.script.fileTokenOf
import com.fairyteam.fairyflasherx.script.isLockStep
import com.fairyteam.fairyflasherx.script.isWipeStep
import com.fairyteam.fairyflasherx.usb.CancelToken
import com.fairyteam.fairyflasherx.usb.LinkKind
import com.fairyteam.fairyflasherx.usb.StopRequestedException
import com.fairyteam.fairyflasherx.usb.UsbCandidate
import com.fairyteam.fairyflasherx.usb.UsbLink
import com.fairyteam.fairyflasherx.usb.UsbScan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DeviceEntry(val key: String, val kind: LinkKind, val vidPid: String, val permitted: Boolean)

class DeviceInfo(
    val model: String = "",
    val android: String = "",
    val state: String = "",
    val extra: String = ""
)

class PartitionInfo(val name: String, val size: String, val type: String)

class ZipItem(val file: TreeFile, val partition: String, val selected: Boolean)

class StepView(val step: ScriptStep, val file: TreeFile?, val missing: Boolean, val approx: Boolean = false)

enum class FlashMode(val label: String) {
    NORMAL("Normal (Recommended)"),
    ALL_SLOTS("Both slots (_a and _b)"),
    SLOT_A("Slot A only (_a)"),
    SLOT_B("Slot B only (_b)"),
    BOOT_ONLY("Boot once (do not flash)")
}

class FlasherViewModel(private val app: Application) : AndroidViewModel(app) {

    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val prefs = app.getSharedPreferences("fairy_prefs", Context.MODE_PRIVATE)
    private val keys: AdbKeys by lazy { AdbKeys(app.filesDir) }
    private val permLatches = ConcurrentHashMap<String, CountDownLatch>()
    private val askedPermission = HashSet<String>()
    private var lastInfoKey = ""
    private var candidates: List<UsbCandidate> = emptyList()
    private var cancelToken = CancelToken()
    private val meter = TransferMeter()

    // ---------------------------------------------------------------- observable state

    var devices by mutableStateOf<List<DeviceEntry>>(emptyList())
        private set
    var info by mutableStateOf(DeviceInfo())
        private set

    var busy by mutableStateOf(false)
        private set
    var busyTitle by mutableStateOf("")
        private set
    var progressValue by mutableStateOf(-1f)
        private set
    var progressLabel by mutableStateOf("")
        private set

    var logLines by mutableStateOf<List<String>>(emptyList())
        private set
    var showLog by mutableStateOf(false)

    var shellOutput by mutableStateOf("")
        private set
    var logcatOutput by mutableStateOf("")
        private set
    var packages by mutableStateOf<List<String>>(emptyList())
        private set
    var packageFilter by mutableStateOf("user")
        private set
    var partitions by mutableStateOf<List<PartitionInfo>>(emptyList())
        private set
    var showPartitions by mutableStateOf(false)
    var deviceAnti by mutableStateOf<Int?>(null)
        private set

    // Wireless ADB (TCP)
    var wirelessEndpoint by mutableStateOf("")
    var wirelessConnected by mutableStateOf(false)
        private set

    // Command histories
    var fbHistory by mutableStateOf<List<String>>(emptyList())
        private set
    var adbHistory by mutableStateOf<List<String>>(emptyList())
        private set

    // Hash verifier
    var hashFileName by mutableStateOf("")
        private set
    var fileHashes by mutableStateOf<FileHashes?>(null)
        private set
    var showHashDialog by mutableStateOf(false)

    // OTA payload.bin extractor
    var payloadUri by mutableStateOf<Uri?>(null)
        private set
    var payloadName by mutableStateOf("")
        private set
    private var payloadZipEntry: ZipEntryRef? = null
    var payloadManifest by mutableStateOf<PayloadManifest?>(null)
        private set

    // GSI Wizard
    var gsiImageUri by mutableStateOf<Uri?>(null)
        private set
    var gsiImageName by mutableStateOf("")
        private set
    var gsiVbmetaUri by mutableStateOf<Uri?>(null)
        private set
    var gsiVbmetaName by mutableStateOf("")
        private set
    var gsiAutoFastbootd by mutableStateOf(true)
    var gsiDeleteProduct by mutableStateOf(true)
    var gsiWipeData by mutableStateOf(true)
    var gsiRebootAfter by mutableStateOf(false)

    // Script pre-flash safety guards
    var scriptGuards by mutableStateOf(ScriptGuards(emptyList(), null))
        private set

    // image flash
    var imageUri by mutableStateOf<Uri?>(null)
        private set
    var imageName by mutableStateOf("")
        private set
    var flashPartition by mutableStateOf("")
    var flashMode by mutableStateOf(FlashMode.NORMAL)
    var disableVerity by mutableStateOf(false)
    var disableVerification by mutableStateOf(false)

    // zip with several images (Image tab)
    var zipName by mutableStateOf("")
        private set
    var zipItems by mutableStateOf<List<ZipItem>>(emptyList())
        private set
    var zipNotice by mutableStateOf("")
        private set
    var partitionsLoading by mutableStateOf(false)
        private set

    // script flash
    var scriptName by mutableStateOf("")
        private set
    var folderName by mutableStateOf("")
        private set
    var steps by mutableStateOf<List<StepView>>(emptyList())
        private set
    var treeFileCount by mutableStateOf(0)
        private set
    var keepData by mutableStateOf(true)
    var skipLock by mutableStateOf(true)
    /** When ON, actions whose image is not in the folder are skipped instead of blocking the flash.
     *  OFF by default: flashing a ROM with some images missing can leave the phone unbootable. */
    var skipMissing by mutableStateOf(false)

    // flash checklist (script flash): 0 waiting, 1 running, 2 done, 3 failed, 4 skipped
    var stepLabels by mutableStateOf<List<String>>(emptyList())
    var stepStates by mutableStateOf<List<Int>>(emptyList())
    var stepMessages by mutableStateOf<List<String>>(emptyList())
    /** Index of the step that failed and waits for Retry / Skip / Abort, or -1. */
    var failedIndex by mutableStateOf(-1)
    private val decisions = java.util.concurrent.LinkedBlockingQueue<Int>()
    private val stepLock = Any()
    private val stepStatesBuf = ArrayList<Int>()
    private val stepMessagesBuf = ArrayList<String>()
    private val scriptStepOffset = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun hasAdbDevice(): Boolean = wirelessConnected || devices.any { it.kind == LinkKind.ADB && it.permitted }

    fun hasFastbootDevice(): Boolean = devices.any { it.kind == LinkKind.FASTBOOT && it.permitted }

    fun decideStep(choice: Int) { decisions.offer(choice) }

    fun clearSteps() {
        synchronized(stepLock) {
            stepStatesBuf.clear()
            stepMessagesBuf.clear()
        }
        onMain {
            stepLabels = emptyList()
            stepStates = emptyList()
            stepMessages = emptyList()
            failedIndex = -1
        }
    }

    private fun initSteps(labels: List<String>) {
        val states = List(labels.size) { 0 }
        val msgs = List(labels.size) { "" }
        synchronized(stepLock) {
            stepStatesBuf.clear()
            stepStatesBuf.addAll(states)
            stepMessagesBuf.clear()
            stepMessagesBuf.addAll(msgs)
        }
        onMain {
            stepLabels = labels
            stepStates = states
            stepMessages = msgs
            failedIndex = -1
        }
    }

    private fun setStep(index: Int, state: Int, message: String) {
        val snapStates: List<Int>
        val snapMsgs: List<String>
        synchronized(stepLock) {
            if (index !in stepStatesBuf.indices) return
            stepStatesBuf[index] = state
            stepMessagesBuf[index] = message
            snapStates = ArrayList(stepStatesBuf)
            snapMsgs = ArrayList(stepMessagesBuf)
        }
        onMain {
            stepStates = snapStates
            stepMessages = snapMsgs
        }
    }
    /** True while the plan was built automatically from the folder (no script picked). */
    private var autoPlan = false
    private var parsedSteps: List<ScriptStep> = emptyList()
    private var treeFiles: List<TreeFile> = emptyList()

    // sideload
    var sideloadUri by mutableStateOf<Uri?>(null)
        private set
    var sideloadName by mutableStateOf("")
        private set
    var sideloadSize by mutableStateOf(0L)
        private set

    // ---------------------------------------------------------------- log + progress

    private val logLock = Any()
    private val logBuffer = ArrayList<String>()
    private var lastProgressTs = 0L

    fun addLog(line: String) {
        val snapshot: List<String>
        synchronized(logLock) {
            logBuffer.add(line)
            while (logBuffer.size > 600) logBuffer.removeAt(0)
            snapshot = ArrayList(logBuffer)
        }
        onMain { logLines = snapshot }
    }

    fun clearLog() {
        synchronized(logLock) {
            logBuffer.clear()
        }
        onMain { logLines = emptyList() }
    }

    private fun postProgress(fraction: Float, text: String) {
        val safe = if (fraction.isNaN() || fraction.isInfinite()) -1f
        else if (fraction < 0f) -1f
        else fraction.coerceIn(0f, 1f)
        val now = System.currentTimeMillis()
        if (safe >= 0f && safe < 0.999f && now - lastProgressTs < 120) return
        lastProgressTs = now
        onMain {
            progressValue = safe
            progressLabel = text
        }
        FlashForegroundService.update(app, busyTitle, text, safe)
    }

    private fun postByteProgress(done: Long, total: Long, fraction: Float, text: String) {
        val rate = meter.format(done, total)
        val label = if (rate.isNotEmpty()) "$text  •  $rate" else text
        postProgress(fraction, label)
    }

    fun hostBatteryPercent(): Int {
        return try {
            val bm = app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        } catch (_: Exception) {
            -1
        }
    }

    fun isHostCharging(): Boolean {
        return try {
            val bm = app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.isCharging
        } catch (_: Exception) {
            false
        }
    }

    fun lowBatteryWarning(): String? {
        val pct = hostBatteryPercent()
        if (pct in 1..19 && !isHostCharging()) {
            return "Host phone battery is low ($pct%) and not charging. Plug in or charge above 20% before flashing."
        }
        return null
    }

    fun fullLogForExport(): String {
        val hdr = buildString {
            append("Fairy Flasher X Log\n")
            if (info.model.isNotEmpty() || info.state.isNotEmpty()) {
                append("Device: ").append(info.model.ifEmpty { "-" })
                    .append(" | Mode: ").append(info.state.ifEmpty { "-" })
                if (info.android.isNotEmpty()) append(" | Android: ").append(info.android)
                if (info.extra.isNotEmpty()) append(" | ").append(info.extra)
                append('\n')
            }
            if (wirelessConnected) append("Wireless ADB: ").append(wirelessEndpoint).append('\n')
            append("----------------------------------------\n")
        }
        return hdr + logLines.joinToString("\n")
    }

    fun exportTextToUri(content: String, out: Uri, label: String = "log") {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val os = app.contentResolver.openOutputStream(out) ?: throw IOException("Cannot write file")
                os.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                addLog("Saved $label successfully.")
            } catch (e: Exception) {
                addLog("Could not save $label: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    private fun loadHistory(key: String): List<String> {
        val raw = prefs.getString(key, "") ?: ""
        return if (raw.isEmpty()) emptyList() else raw.split("\u001F").filter { it.isNotBlank() }
    }

    private fun pushHistory(key: String, current: List<String>, cmd: String): List<String> {
        val c = cmd.trim()
        if (c.isEmpty()) return current
        val next = (listOf(c) + current.filter { it != c }).take(15)
        prefs.edit().putString(key, next.joinToString("\u001F")).apply()
        return next
    }

    // ---------------------------------------------------------------- USB plumbing

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action
            if (action == ACTION_PERMISSION) {
                val dev = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                val latch = if (dev != null) permLatches[dev.deviceName] else null
                if (latch != null) latch.countDown() else for (l in permLatches.values) l.countDown()
                scan()
            } else if (action == UsbManager.ACTION_USB_DEVICE_ATTACHED || action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                scan()
            }
        }
    }

    init {
        val filter = IntentFilter()
        filter.addAction(ACTION_PERMISSION)
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        wirelessEndpoint = prefs.getString("wifi_adb_ep", "") ?: ""
        fbHistory = loadHistory("fb_hist")
        adbHistory = loadHistory("adb_hist")
        FlashForegroundService.onStopRequested = { stop() }
        cleanStaleTempFiles()
        addLog("Fairy Flasher X is ready. Connect a phone with a USB OTG cable or Wireless ADB.")
    }

    /** Unpacked zip entries are deleted after use, but a crash or force stop can leave them behind (GBs). */
    private fun cleanStaleTempFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                app.cacheDir.listFiles { f ->
                    (f.name.startsWith("fairy_") && (f.name.endsWith(".bin") || f.name.endsWith(".img")))
                }?.forEach { it.delete() }
            } catch (e: Exception) {
                // not important
            }
        }
    }

    override fun onCleared() {
        FlashForegroundService.onStopRequested = null
        FlashForegroundService.stop(app)
        try {
            app.unregisterReceiver(receiver)
        } catch (e: Exception) {
            // already gone
        }
    }

    private fun requestPermissionFor(device: UsbDevice) {
        val intent = Intent(ACTION_PERMISSION).setPackage(app.packageName)
        val pi = PendingIntent.getBroadcast(
            app, 0, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        usb.requestPermission(device, pi)
    }

    fun requestPermission() {
        val c = candidates.firstOrNull() ?: return
        requestPermissionFor(c.device)
    }

    private fun ensurePermission(device: UsbDevice, cancel: CancelToken) {
        if (usb.hasPermission(device)) return
        val latch = CountDownLatch(1)
        permLatches[device.deviceName] = latch
        try {
            addLog("Requesting USB permission - tap OK on the popup")
            requestPermissionFor(device)
            var waited = 0L
            while (waited < 60_000L && !latch.await(250, TimeUnit.MILLISECONDS)) {
                cancel.check()
                waited += 250
            }
        } finally {
            permLatches.remove(device.deviceName)
        }
        if (!usb.hasPermission(device)) throw IOException("USB permission was denied")
    }

    /** Called from the UI every second or so, and from USB broadcasts. */
    fun scan() {
        val found: List<UsbCandidate> = try {
            UsbScan.find(usb)
        } catch (e: Exception) {
            emptyList()
        }
        candidates = found
        val fresh = found.map { DeviceEntry(it.key, it.kind, it.vidPid, usb.hasPermission(it.device)) }
        var same = fresh.size == devices.size
        if (same) {
            for (i in fresh.indices) {
                if (fresh[i].key != devices[i].key || fresh[i].permitted != devices[i].permitted) same = false
            }
        }
        if (!same) devices = fresh
        val activeKeys = found.mapTo(HashSet()) { it.key }
        askedPermission.retainAll(activeKeys)
        val primary = found.firstOrNull()
        if (primary == null) {
            if (lastInfoKey.isNotEmpty()) {
                lastInfoKey = ""
                if (!wirelessConnected) {
                    info = DeviceInfo()
                    packages = emptyList()
                }
                partitions = emptyList()
                deviceAnti = null
            }
            return
        }
        if (!usb.hasPermission(primary.device)) {
            if (askedPermission.add(primary.key)) requestPermissionFor(primary.device)
            return
        }
        if (primary.key != lastInfoKey && !busy) {
            lastInfoKey = primary.key
            refreshInfo()
        }
    }

    private fun modeName(kind: LinkKind): String = if (kind == LinkKind.ADB) "ADB" else "Fastboot"

    // ---------------------------------------------------------------- session

    private inner class Session(val cancel: CancelToken) : ScriptHost, Closeable {
        private var adbTransport: AdbTransport? = null
        private var adbConn: AdbConnection? = null
        private var fbLink: UsbLink? = null
        private var fbClient: FastbootClient? = null

        private fun await(kind: LinkKind, waitMs: Long): UsbCandidate {
            val deadline = System.currentTimeMillis() + waitMs
            var announced = false
            while (true) {
                cancel.check()
                val all = UsbScan.find(usb)
                val hit = all.firstOrNull { it.kind == kind }
                if (hit != null) return hit
                if (System.currentTimeMillis() >= deadline) {
                    val other = all.firstOrNull()
                    if (other != null) {
                        throw IOException(
                            "The connected device is in " + modeName(other.kind) +
                                " mode, but this action needs " + modeName(kind) + " mode"
                        )
                    }
                    if (kind == LinkKind.ADB) {
                        throw IOException("No ADB device found. Enable USB debugging (or boot to recovery) and connect with an OTG cable.")
                    }
                    throw IOException("No fastboot device found. Boot the phone to bootloader mode and connect with an OTG cable.")
                }
                if (!announced && waitMs > 0) {
                    addLog("Waiting for a " + modeName(kind) + " device...")
                    announced = true
                }
                cancel.sleep(400)
            }
        }

        override fun reconnectFastboot(waitMs: Long): FastbootClient {
            closeFastboot()
            cancel.sleep(3000)
            return fastboot(waitMs)
        }

        override fun stepState(index: Int, state: Int, message: String) {
            setStep(scriptStepOffset + index, state, message)
        }

        override fun onStepFailed(index: Int, message: String): Int {
            decisions.clear()
            onMain { failedIndex = scriptStepOffset + index }
            try {
                while (true) {
                    cancel.check()
                    val d = decisions.poll(250, TimeUnit.MILLISECONDS)
                    if (d != null) return d
                }
            } finally {
                onMain { failedIndex = -1 }
            }
        }

        override fun adb(waitMs: Long): AdbConnection {
            val existing = adbConn
            if (existing != null) return existing
            // Prefer USB OTG ADB when attached; fall back to Wireless ADB if connected.
            val usbHit = UsbScan.find(usb).firstOrNull { it.kind == LinkKind.ADB }
            if (usbHit == null && wirelessConnected && wirelessEndpoint.isNotBlank()) {
                return openWirelessAdb(wirelessEndpoint)
            }
            val cand = await(LinkKind.ADB, waitMs)
            ensurePermission(cand.device, cancel)
            val link = UsbLink(usb, cand.device, cand.iface, cancel)
            link.open()
            val transport = UsbAdbTransport(link)
            val conn = AdbConnection(transport, keys, { msg -> addLog(msg) }, cancel)
            try {
                conn.connect()
            } catch (e: Throwable) {
                transport.close()
                throw e
            }
            adbTransport = transport
            adbConn = conn
            return conn
        }

        fun openWirelessAdb(endpoint: String): AdbConnection {
            val parsed = parseHostPort(endpoint)
                ?: throw IOException("Enter host:port (for example 192.168.1.25:5555)")
            val tcp = TcpAdbTransport(parsed.first, parsed.second, cancel)
            tcp.open()
            val conn = AdbConnection(tcp, keys, { msg -> addLog(msg) }, cancel)
            try {
                conn.connect()
            } catch (e: Throwable) {
                tcp.close()
                throw e
            }
            adbTransport = tcp
            adbConn = conn
            return conn
        }

        override fun fastboot(waitMs: Long): FastbootClient {
            val existing = fbClient
            if (existing != null) return existing
            val cand = await(LinkKind.FASTBOOT, waitMs)
            ensurePermission(cand.device, cancel)
            val link = UsbLink(usb, cand.device, cand.iface, cancel)
            link.open()
            val client = FastbootClient(link) { msg -> addLog(msg) }
            try {
                client.resync()
            } catch (e: Throwable) {
                link.close()
                throw e
            }
            fbLink = link
            fbClient = client
            return client
        }

        override fun closeAdb() {
            try {
                adbConn?.close()
            } catch (e: Exception) {
                // ignore
            }
            adbTransport?.close()
            adbConn = null
            adbTransport = null
        }

        override fun closeFastboot() {
            fbLink?.close()
            fbClient = null
            fbLink = null
        }

        override fun log(text: String) {
            addLog(text)
        }

        override fun progress(fraction: Float, text: String) {
            postProgress(fraction, text)
        }

        override fun byteProgress(done: Long, total: Long, fraction: Float, text: String) {
            postByteProgress(done, total, fraction, text)
        }

        override fun open(file: TreeFile): ImageSource {
            val ze = file.zipEntry
            val base = UriImageSource(app.contentResolver, file.uri)
            if (ze == null) return base
            return ZipSupport.open(base, ze, app.cacheDir, { cancel.check() }) { d, t ->
                postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Unpacking " + file.name)
            }
        }

        override fun close() {
            closeAdb()
            closeFastboot()
        }
    }

    private fun parseHostPort(raw: String): Pair<String, Int>? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val host = t.substringBefore(':').trim()
        val portStr = if (t.contains(':')) t.substringAfter(':').trim() else "5555"
        val port = portStr.toIntOrNull() ?: return null
        if (host.isEmpty() || port !in 1..65535) return null
        return Pair(host, port)
    }

    private fun launchOp(
        title: String,
        quiet: Boolean = false,
        foreground: Boolean = false,
        block: suspend (Session) -> Unit
    ) {
        if (busy) {
            addLog("Another operation is still running")
            return
        }
        busy = true
        busyTitle = title
        progressValue = -1f
        progressLabel = ""
        meter.reset()
        val token = CancelToken()
        cancelToken = token
        val useFgs = foreground && !quiet
        var localWakeLock: PowerManager.WakeLock? = null
        if (!quiet) {
            addLog("> $title")
            lowBatteryWarning()?.let { addLog("WARNING: $it") }
        }
        if (useFgs) {
            try {
                val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
                val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FairyFlasherX:OpWakeLock")
                wl.setReferenceCounted(false)
                wl.acquire(60L * 60_000L)
                localWakeLock = wl
            } catch (_: Throwable) {
            }
            FlashForegroundService.start(app, title)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val session = Session(token)
            try {
                block(session)
                if (!quiet) addLog("OK  $title - done")
            } catch (e: StopRequestedException) {
                addLog("Stopped by user")
            } catch (e: Throwable) {
                addLog("ERROR  $title failed: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                session.close()
                if (useFgs) FlashForegroundService.stop(app)
                try {
                    localWakeLock?.let { if (it.isHeld) it.release() }
                } catch (_: Throwable) {
                }
                withContext(NonCancellable + Dispatchers.Main) {
                    busy = false
                    progressValue = -1f
                    progressLabel = ""
                    scan()
                }
            }
        }
    }

    fun stop() {
        cancelToken.cancelled = true
    }

    // ---------------------------------------------------------------- device info

    fun refreshInfo() {
        if ((candidates.isEmpty() && !wirelessConnected) || busy) return
        launchOp("Reading device info", true) { s -> readInfo(s) }
    }

    private fun readInfo(s: Session, expectedKind: LinkKind? = null): DeviceInfo? {
        val usbKind = UsbScan.find(usb).firstOrNull()?.kind
        val kind = expectedKind ?: usbKind ?: (if (wirelessConnected) LinkKind.ADB else return null)
        return if (kind == LinkKind.ADB) {
            val c = s.adb(0L)
            val model = c.bannerProp("ro.product.model") ?: c.bannerProp("ro.product.name") ?: ""
            var android = ""
            if (c.state == "device" || c.state == "recovery") {
                try {
                    android = c.shell("getprop ro.build.version.release", 10_000L).trim()
                } catch (e: StopRequestedException) {
                    throw e
                } catch (e: Exception) {
                    android = ""
                }
            }
            val viaWifi = usbKind != LinkKind.ADB && wirelessConnected
            val nextInfo = DeviceInfo(model, android, c.state, if (viaWifi) "Wi-Fi: $wirelessEndpoint" else "")
            onMain {
                info = nextInfo
                deviceAnti = null
            }
            nextInfo
        } else {
            val fb = s.fastboot(0L)
            val product = fb.getvar("product") ?: ""
            val userspace = fb.isUserspace()
            val unlocked = fb.getvar("unlocked")
            val slot = fb.currentSlot()
            val anti = fb.getvar("anti")?.toIntOrNull()
            val extra = StringBuilder()
            if (unlocked != null) extra.append("Bootloader unlocked: ").append(unlocked).append("  ")
            if (slot != null) extra.append("Slot: ").append(slot).append("  ")
            if (anti != null) extra.append("ARB: ").append(anti)
            val nextInfo = DeviceInfo(product, "", if (userspace) "fastbootd" else "bootloader", extra.toString().trim())
            onMain {
                deviceAnti = anti
                info = nextInfo
            }
            nextInfo
        }
    }

    // ---------------------------------------------------------------- ADB actions

    fun adbConnectWireless(endpoint: String) {
        val clean = endpoint.trim()
        if (parseHostPort(clean) == null) {
            addLog("Enter a valid IP:Port (e.g. 192.168.1.25:5555)")
            return
        }
        val normalized = if (clean.contains(':')) clean else "$clean:5555"
        wirelessEndpoint = normalized
        prefs.edit().putString("wifi_adb_ep", normalized).apply()
        launchOp("Connect Wireless ADB $normalized") { s ->
            val c = s.openWirelessAdb(normalized)
            val model = c.bannerProp("ro.product.model") ?: c.bannerProp("ro.product.name") ?: ""
            val android = try {
                if (c.state == "device" || c.state == "recovery") c.shell("getprop ro.build.version.release", 10_000L).trim() else ""
            } catch (_: Exception) { "" }
            withContext(Dispatchers.Main) {
                wirelessConnected = true
                info = DeviceInfo(model, android, c.state, "Wi-Fi: $normalized")
            }
            addLog("Wireless ADB ready: $normalized" + (if (model.isNotEmpty()) " ($model)" else ""))
        }
    }

    fun adbDisconnectWireless() {
        wirelessConnected = false
        if (candidates.isEmpty()) {
            info = DeviceInfo()
            packages = emptyList()
        }
        addLog("Wireless ADB disconnected.")
    }

    /** Switches a USB-connected ADB device to TCP port 5555 and auto-detects its Wi-Fi IP. */
    fun adbEnableTcpip() {
        launchOp("Enable Wireless ADB (port 5555)") { s ->
            val c = s.adb(0L)
            val ip = c.getWifiIp()
            val reply = c.enableTcpip(5555)
            if (reply.isNotEmpty()) addLog(reply)
            if (ip != null) {
                val ep = "$ip:5555"
                withContext(Dispatchers.Main) {
                    wirelessEndpoint = ep
                    prefs.edit().putString("wifi_adb_ep", ep).apply()
                }
                addLog("Target Wi-Fi IP detected: $ep. You can unplug OTG and tap Connect.")
            } else {
                addLog("TCP/IP 5555 enabled. Check the target phone's Wi-Fi IP and tap Connect.")
            }
        }
    }

    fun adbDetect() {
        launchOp("Detect ADB device") { s ->
            val d = readInfo(s, LinkKind.ADB) ?: return@launchOp
            addLog("Mode: " + d.state + (if (d.model.isNotEmpty()) "   Model: " + d.model else "") +
                (if (d.android.isNotEmpty()) "   Android: " + d.android else ""))
        }
    }

    fun adbReboot(target: String) {
        val name = if (target.isEmpty()) "system" else target
        launchOp("ADB reboot to $name") { s ->
            s.adb(0L).reboot(target)
            addLog("Reboot command sent")
        }
    }

    fun adbShellRun(command: String) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return
        adbHistory = pushHistory("adb_hist", adbHistory, trimmed)
        launchOp("Shell: $trimmed") { s ->
            val out = s.adb(0L).shell(trimmed)
            val display = if (out.isBlank()) "(no output)" else out
            onMain { shellOutput = display }
            addLog("$ $trimmed")
            for (l in out.trimEnd().split('\n').take(200)) addLog(l)
        }
    }

    fun adbInstall(uri: Uri) {
        val name = queryName(uri)
        launchOp("Install $name", foreground = true) { s ->
            val c = s.adb(0L)
            val splitEntries = try {
                UriImageSource(app.contentResolver, uri).use { probe ->
                    if (ZipSupport.isZip(probe)) {
                        val all = ZipSupport.list(probe)
                        val isStandardApk = all.any { it.name == "AndroidManifest.xml" }
                        if (!isStandardApk) all.filter { it.name.lowercase().endsWith(".apk") } else emptyList()
                    } else {
                        emptyList()
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }

            if (splitEntries.isNotEmpty()) {
                installSplitBundle(c, uri, name, splitEntries, s.cancel)
                return@launchOp
            }

            val tmp = "/data/local/tmp/fairy_install.apk"
            UriImageSource(app.contentResolver, uri).use { src ->
                addLog("Copying " + name + " (" + formatSize(src.size) + ") to the device")
                c.push(src, tmp) { d, t ->
                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Copying $name")
                }
            }
            postProgress(-1f, "Installing...")
            val out = c.shell("pm install -r $tmp", 300_000L)
            addLog(out.trim())
            try {
                c.shell("rm -f $tmp", 20_000L)
            } catch (_: Exception) {
            }
            if (!out.contains("Success")) throw IOException("Install failed: " + out.trim())
        }
    }

    private fun installSplitBundle(
        c: AdbConnection,
        uri: Uri,
        bundleName: String,
        apks: List<ZipEntryRef>,
        cancel: CancelToken
    ) {
        val totalSize = apks.sumOf { it.size.coerceAtLeast(0L) }
        addLog("Split APK bundle detected ($bundleName): ${apks.size} APKs (${formatSize(totalSize)})")
        val createOut = c.shell("pm install-create -r -S $totalSize", 30_000L).trim()
        val sessionId = Regex("\\[(\\d+)]").find(createOut)?.groupValues?.getOrNull(1)
            ?: throw IOException("Could not create install session: $createOut")
        var committed = false
        val pushedTemps = ArrayList<String>()
        try {
            var doneTotal = 0L
            for ((idx, entry) in apks.withIndex()) {
                cancel.check()
                val shortName = entry.name.substringAfterLast('/')
                val remoteTmp = "/data/local/tmp/fairy_split_$idx.apk"
                val baseSrc = UriImageSource(app.contentResolver, uri)
                ZipSupport.open(baseSrc, entry, app.cacheDir, { cancel.check() }) { d, t ->
                    postByteProgress(d, t, if (t > 0) (idx + d.toFloat() / t) / apks.size else -1f, "Unpacking $shortName")
                }.use { apkSrc ->
                    addLog("  [${idx + 1}/${apks.size}] $shortName (${formatSize(apkSrc.size)})")
                    pushedTemps.add(remoteTmp)
                    c.push(apkSrc, remoteTmp) { d, t ->
                        val overallDone = doneTotal + d
                        postByteProgress(
                            overallDone, maxOf(totalSize, 1L),
                            if (totalSize > 0) overallDone.toFloat() / totalSize else -1f,
                            "Pushing $shortName"
                        )
                    }
                    val writeOut = c.shell(
                        "pm install-write -S ${apkSrc.size} $sessionId split_$idx.apk < $remoteTmp",
                        120_000L
                    ).trim()
                    if (!writeOut.contains("Success")) {
                        throw IOException("install-write failed for $shortName: $writeOut")
                    }
                    doneTotal += apkSrc.size
                }
                try { c.shell("rm -f $remoteTmp", 15_000L) } catch (_: Exception) {}
            }
            postProgress(-1f, "Committing split APK install...")
            val commitOut = c.shell("pm install-commit $sessionId", 300_000L).trim()
            addLog(commitOut)
            if (!commitOut.contains("Success")) throw IOException("Split install failed: $commitOut")
            committed = true
        } finally {
            if (!committed) {
                try { c.shell("pm install-abandon $sessionId", 15_000L) } catch (_: Exception) {}
            }
            for (t in pushedTemps) {
                try { c.shell("rm -f $t", 10_000L) } catch (_: Exception) {}
            }
        }
    }

    fun adbListPackages(filter: String = packageFilter) {
        packageFilter = filter
        launchOp("List $filter apps") { s ->
            val list = s.adb(0L).listPackages(filter)
            onMain { packages = list }
            addLog("Found ${list.size} $filter apps")
        }
    }

    private fun validPackage(pkg: String): String? {
        val p = pkg.trim()
        if (!Regex("^[A-Za-z0-9._]+$").matches(p)) {
            addLog("Invalid package name")
            return null
        }
        return p
    }

    fun adbUninstall(pkg: String) {
        val p = validPackage(pkg) ?: return
        launchOp("Uninstall $p") { s ->
            val out = s.adb(0L).shell("pm uninstall $p", 60_000L)
            addLog(out.trim())
            if (!out.contains("Success")) throw IOException("Uninstall failed: " + out.trim())
        }
    }

    /** Safe reversible debloat for system/bloatware apps without root (`pm uninstall -k --user 0`). */
    fun adbDebloat(pkg: String) {
        val p = validPackage(pkg) ?: return
        launchOp("Debloat $p (user 0)") { s ->
            val out = s.adb(0L).shell("pm uninstall -k --user 0 $p", 60_000L)
            addLog(out.trim())
            if (!out.contains("Success")) throw IOException("Debloat failed: " + out.trim())
        }
    }

    /** Restores a previously debloated system app (`cmd package install-existing`). */
    fun adbRestorePackage(pkg: String) {
        val p = validPackage(pkg) ?: return
        launchOp("Restore $p") { s ->
            val out = s.adb(0L).shell("cmd package install-existing $p", 60_000L)
            addLog(out.trim())
            if (!out.contains("installed", ignoreCase = true) && !out.contains("Success")) {
                throw IOException("Restore failed: " + out.trim())
            }
        }
    }

    fun adbSetPackageEnabled(pkg: String, enable: Boolean) {
        val p = validPackage(pkg) ?: return
        val verb = if (enable) "Enable" else "Disable"
        val cmd = if (enable) "pm enable $p" else "pm disable-user --user 0 $p"
        launchOp("$verb $p") { s ->
            val out = s.adb(0L).shell(cmd, 60_000L)
            addLog(out.trim())
        }
    }

    fun adbBackupApk(pkg: String, out: Uri) {
        val p = validPackage(pkg) ?: return
        launchOp("Backup APK $p", foreground = true) { s ->
            val c = s.adb(0L)
            val remote = c.packageApkPath(p) ?: throw IOException("Could not find APK path for $p")
            addLog("Pulling $remote")
            val stream = app.contentResolver.openOutputStream(out) ?: throw IOException("Cannot write destination APK")
            stream.use { os ->
                c.pull(remote, os) { d, t ->
                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Backing up $p")
                }
            }
        }
    }

    fun adbCaptureLogcat(mode: String) {
        launchOp("Capture logcat ($mode)") { s ->
            val out = s.adb(0L).captureLogcat(mode)
            val display = if (out.isBlank()) "(no logcat output)" else out
            onMain { logcatOutput = display }
            addLog("Captured " + out.lines().size + " lines ($mode)")
        }
    }

    fun adbCaptureScreenshot(out: Uri) {
        launchOp("Capture screenshot", foreground = true) { s ->
            val c = s.adb(0L)
            val stream = app.contentResolver.openOutputStream(out) ?: throw IOException("Cannot write screenshot PNG")
            stream.use { os ->
                c.captureScreenshot(os) { d, t ->
                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Saving screenshot")
                }
            }
        }
    }

    fun adbPush(uri: Uri, remoteDir: String) {
        val name = queryName(uri)
        var target = remoteDir.trim()
        if (target.isEmpty()) target = "/sdcard/Download/"
        if (target.endsWith("/")) target += name
        val finalTarget = target
        launchOp("Push $name", foreground = true) { s ->
            val c = s.adb(0L)
            UriImageSource(app.contentResolver, uri).use { src ->
                addLog("Pushing to $finalTarget (" + formatSize(src.size) + ")")
                c.push(src, finalTarget) { d, t ->
                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Pushing $name")
                }
            }
        }
    }

    fun adbPull(remote: String, out: Uri) {
        val r = remote.trim()
        if (r.isEmpty()) {
            addLog("Enter the remote file path")
            return
        }
        launchOp("Pull $r", foreground = true) { s ->
            val c = s.adb(0L)
            val stream = app.contentResolver.openOutputStream(out) ?: throw IOException("Cannot write the destination file")
            stream.use { os ->
                c.pull(r, os) { d, t ->
                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Pulling " + formatSize(d))
                }
            }
        }
    }

    // ---------------------------------------------------------------- Fastboot actions

    fun fbDetect() {
        launchOp("Detect fastboot device") { s ->
            val d = readInfo(s, LinkKind.FASTBOOT) ?: return@launchOp
            addLog("Mode: " + d.state + (if (d.model.isNotEmpty()) "   Product: " + d.model else "") +
                (if (d.extra.isNotEmpty()) "   " + d.extra else ""))
            val fb = s.fastboot(0L)
            addLog("Max download size: " + formatSize(fb.getMaxDownload()))
        }
    }

    fun fbReboot(target: String) {
        val name = if (target.isEmpty()) "system" else target
        launchOp("Fastboot reboot to $name") { s ->
            s.fastboot(0L).reboot(target)
            addLog("Reboot command sent")
        }
    }

    fun fbPartitionInfo() {
        loadPartitions(true)
    }

    /** Reads every partition the bootloader reports (getvar all, with a probe fallback). */
    fun loadPartitions(show: Boolean) {
        if (busy) return
        partitionsLoading = true
        launchOp("Read partition info", quiet = !show) { s ->
            try {
                val fb = s.fastboot(0L)
                val lines = fb.getAllVars()
                val sizes = LinkedHashMap<String, String>()
                val types = HashMap<String, String>()
                val logical = HashSet<String>()
                val other = ArrayList<String>()
                for (l in lines) {
                    val t = l.trim().removePrefix("(bootloader)").trim()
                    if (t.startsWith("partition-size:")) {
                        val rest = t.removePrefix("partition-size:")
                        sizes[rest.substringBefore(':').trim()] = rest.substringAfter(':', "").trim()
                    } else if (t.startsWith("partition-type:")) {
                        val rest = t.removePrefix("partition-type:")
                        types[rest.substringBefore(':').trim()] = rest.substringAfter(':', "").trim()
                    } else if (t.startsWith("is-logical:")) {
                        val rest = t.removePrefix("is-logical:")
                        if (rest.substringAfter(':', "").trim() == "yes") logical.add(rest.substringBefore(':').trim())
                    } else if (t.isNotEmpty()) {
                        other.add(t)
                    }
                }
                // some bootloaders do not list partitions in "getvar all": ask for the usual names one by one
                if (sizes.isEmpty() && types.isEmpty()) {
                    addLog("Bootloader did not list partitions, probing common names...")
                    for (n in PartitionGuess.COMMON) {
                        s.cancel.check()
                        for (cand in listOf(n, n + "_a", n + "_b")) {
                            val v = fb.getvar("partition-size:$cand")
                            if (v != null && v.isNotBlank()) {
                                sizes[cand] = v.trim()
                                fb.getvar("partition-type:$cand")?.let { types[cand] = it.trim() }
                            }
                        }
                    }
                }
                val names = LinkedHashSet<String>()
                names.addAll(sizes.keys)
                names.addAll(types.keys)
                val sorted = names.sortedWith(compareBy({ it.removeSuffix("_a").removeSuffix("_b") }, { it }))
                val list = sorted.map { n ->
                    val type = (types[n] ?: "") + (if (logical.contains(n)) "  logical" else "")
                    PartitionInfo(n, if (sizes[n] != null) hexSize(sizes[n]!!) else "-", type.trim())
                }
                withContext(Dispatchers.Main) {
                    partitions = list
                    if (show) showPartitions = true
                }
                if (show) {
                    for (l in other.take(40)) addLog(l)
                    addLog("Found " + list.size + " partitions")
                }
            } finally {
                viewModelScope.launch(Dispatchers.Main) { partitionsLoading = false }
            }
        }
    }

    private fun hexSize(v: String): String {
        val t = v.trim()
        val raw = if (t.startsWith("0x") || t.startsWith("0X")) t.substring(2) else t
        val n = raw.toLongOrNull(16)
        return if (n == null) t else formatSize(n)
    }

    fun fbErase(partition: String) {
        val p = partition.trim()
        if (p.isEmpty()) return
        launchOp("Erase $p") { s ->
            val fb = s.fastboot(0L)
            for (t in FastbootFlasher.resolvePartitions(fb, p, null)) {
                addLog("Erasing $t")
                fb.command("erase:$t", 600_000L)
            }
        }
    }

    /** Erases userdata and metadata in one operation (a second erase started right after would be refused as busy). */
    fun fbWipeData() {
        launchOp("Wipe data") { s ->
            val fb = s.fastboot(0L)
            for (p in listOf("userdata", "metadata")) {
                for (t in FastbootFlasher.resolvePartitions(fb, p, null)) {
                    addLog("Erasing $t")
                    try {
                        fb.command("erase:$t", 600_000L)
                    } catch (e: StopRequestedException) {
                        throw e
                    } catch (e: Exception) {
                        addLog("warning: erase $t failed: " + (e.message ?: e.javaClass.simpleName))
                    }
                }
            }
        }
    }

    fun fbSetActive(slot: String) {
        launchOp("Set active slot $slot") { s ->
            s.fastboot(0L).command("set_active:$slot", 30_000L)
        }
    }

    fun fbCustom(text: String) {
        var cmd = text.trim()
        if (cmd.startsWith("fastboot ", ignoreCase = true)) cmd = cmd.substring(9).trim()
        if (cmd.isEmpty()) return
        fbHistory = pushHistory("fb_hist", fbHistory, cmd)
        if (!cmd.contains(':')) {
            val parts = cmd.split(Regex("\\s+"))
            val first = parts[0].lowercase()
            val rest = parts.drop(1)
            when (first) {
                "getvar", "erase", "set_active", "delete-logical-partition", "snapshot-update" -> {
                    if (rest.isEmpty()) {
                        addLog("Missing argument for fastboot $first")
                        return
                    }
                    cmd = first + ":" + rest.joinToString(":")
                }
                "set-active" -> {
                    if (rest.isEmpty()) {
                        addLog("Missing slot for fastboot set-active")
                        return
                    }
                    cmd = "set_active:" + rest[0].removePrefix("_")
                }
                "create-logical-partition", "resize-logical-partition" -> {
                    if (rest.size < 2) {
                        addLog("Usage: $first <partition> <size>")
                        return
                    }
                    cmd = first + ":" + rest[0] + ":" + rest[1]
                }
                "reboot" -> {
                    cmd = if (rest.isEmpty()) "reboot" else "reboot-" + rest[0].lowercase()
                }
            }
        }
        val finalCmd = cmd
        val mayDisconnect = finalCmd == "reboot" || finalCmd.startsWith("reboot-") || finalCmd == "continue"
        launchOp("fastboot $finalCmd") { s ->
            try {
                val r = s.fastboot(0L).command(finalCmd, 300_000L)
                if (r.isNotEmpty()) addLog(r)
            } catch (e: FastbootException) {
                throw e
            } catch (e: IOException) {
                if (!mayDisconnect) throw e
            }
        }
    }

    fun quickReboot(target: String) {
        val kind = candidates.firstOrNull()?.kind
        if (kind == null && wirelessConnected) {
            adbReboot(target)
        } else if (kind == null) {
            addLog("No device connected")
        } else if (kind == LinkKind.ADB) {
            adbReboot(target)
        } else {
            fbReboot(target)
        }
    }

    // ---------------------------------------------------------------- Dynamic Partitions (FastbootD)

    private fun ensureUserspace(s: Session): FastbootClient {
        var fb = s.fastboot(0L)
        if (!fb.isUserspace()) {
            addLog("Dynamic partition edits need FastbootD - rebooting to fastbootd...")
            fb.reboot("fastboot")
            fb = s.reconnectFastboot(120_000L)
            if (!fb.isUserspace()) throw FastbootException("Device did not boot into FastbootD mode")
        }
        return fb
    }

    fun fbCreateLogical(name: String, sizeBytes: Long) {
        val p = name.trim()
        if (p.isEmpty() || sizeBytes < 0L) {
            addLog("Enter a valid partition name and size")
            return
        }
        launchOp("Create logical partition $p") { s ->
            val fb = ensureUserspace(s)
            fb.command("create-logical-partition:$p:$sizeBytes", 120_000L)
            addLog("Created logical partition $p (${formatSize(sizeBytes)})")
        }
    }

    fun fbResizeLogical(name: String, sizeBytes: Long) {
        val p = name.trim()
        if (p.isEmpty() || sizeBytes < 0L) {
            addLog("Enter a valid partition name and size")
            return
        }
        launchOp("Resize logical partition $p") { s ->
            val fb = ensureUserspace(s)
            fb.command("resize-logical-partition:$p:$sizeBytes", 120_000L)
            addLog("Resized $p to ${formatSize(sizeBytes)}")
        }
    }

    fun fbDeleteLogical(name: String) {
        val p = name.trim()
        if (p.isEmpty()) return
        launchOp("Delete logical partition $p") { s ->
            val fb = ensureUserspace(s)
            fb.command("delete-logical-partition:$p", 120_000L)
            addLog("Deleted logical partition $p")
        }
    }

    fun fbSnapshotCancel() {
        launchOp("Cancel snapshot update") { s ->
            val fb = s.fastboot(0L)
            fb.command("snapshot-update:cancel", 120_000L)
            addLog("Snapshot update cancelled")
        }
    }

    // ---------------------------------------------------------------- single image flash

    fun pickImage(uri: Uri) {
        val name = queryName(uri)
        viewModelScope.launch(Dispatchers.IO) {
            val isZip = try {
                UriImageSource(app.contentResolver, uri).use { ZipSupport.isZip(it) }
            } catch (e: Exception) {
                false
            }
            if (!isZip) {
                withContext(Dispatchers.Main) {
                    zipItems = emptyList()
                    zipName = ""
                    zipNotice = ""
                    imageUri = uri
                    imageName = name
                    val g = PartitionGuess.guessOrName(name)
                    if (g != null) flashPartition = g
                }
                return@launch
            }
            try {
                val entries = UriImageSource(app.contentResolver, uri).use { ZipSupport.list(it) }
                val names = entries.map { it.name.lowercase() }
                var notice = ""
                val items = ArrayList<ZipItem>()
                if (names.any { it.endsWith("payload.bin") } || names.contains("meta-inf/com/google/android/update-binary")) {
                    notice = "This is a recovery / OTA zip (not fastboot images). Use the Sideload tab for it."
                } else {
                    for (e in entries) {
                        val base = e.name.substringAfterLast('/')
                        if (!PartitionGuess.isFlashable(base)) continue
                        val g = PartitionGuess.guessOrName(base)
                        items.add(ZipItem(TreeFile(e.name, base, uri, e.size, e), g ?: "", g != null))
                    }
                    items.sortBy { PartitionGuess.order(it.partition) }
                    if (names.any { it.substringAfterLast('/').startsWith("flash_all") }) {
                        notice = "This zip also has a flash script. For the full ROM flow use the Script tab > Select ROM .zip."
                    } else if (items.isEmpty()) {
                        notice = "No flashable images (.img / .bin / .mbn / .elf ...) found in this zip."
                    }
                }
                withContext(Dispatchers.Main) {
                    imageUri = null
                    imageName = ""
                    zipName = name
                    zipItems = items
                    zipNotice = notice
                    if (flashMode == FlashMode.BOOT_ONLY) flashMode = FlashMode.NORMAL
                }
                addLog("Zip opened: " + name + " - " + items.size + " images")
            } catch (e: Exception) {
                addLog("Could not read the zip: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun clearImageSelection() {
        imageUri = null
        imageName = ""
        zipName = ""
        zipItems = emptyList()
        zipNotice = ""
    }

    fun toggleZipItem(index: Int) {
        zipItems = zipItems.mapIndexed { i, z -> if (i == index) ZipItem(z.file, z.partition, !z.selected) else z }
    }

    fun setZipPartition(index: Int, partition: String) {
        zipItems = zipItems.mapIndexed { i, z ->
            if (i == index) ZipItem(z.file, partition.trim(), z.selected || partition.isNotBlank()) else z
        }
    }

    fun selectAllZip(on: Boolean) {
        zipItems = zipItems.map { ZipItem(it.file, it.partition, on && it.partition.isNotBlank()) }
    }

    private fun slotOf(mode: FlashMode): String? = when (mode) {
        FlashMode.ALL_SLOTS -> "all"
        FlashMode.SLOT_A -> "a"
        FlashMode.SLOT_B -> "b"
        else -> null
    }

    fun startZipFlash() {
        val chosen = zipItems.filter { it.selected && it.partition.isNotBlank() }
        if (chosen.isEmpty()) {
            addLog("Tick at least one image and give it a partition")
            return
        }
        if (flashMode == FlashMode.BOOT_ONLY) {
            addLog("Boot once works with a single image only. Pick Normal mode for a zip.")
            return
        }
        val slot = slotOf(flashMode)
        val name = zipName
        launchOp("Flash " + chosen.size + " images from " + name, foreground = true) { s ->
            var fb = s.fastboot(0L)
            for ((n, item) in chosen.withIndex()) {
                s.cancel.check()
                s.open(item.file).use { src ->
                    // unpacking can take minutes; start the flash on a fresh USB connection
                    s.closeFastboot()
                    fb = s.fastboot(15_000L)
                    fb = FastbootFlasher.ensureFastbootdFor(fb, item.partition, { msg -> addLog(msg) }) {
                        s.reconnectFastboot(120_000L)
                    }
                    val maxDl = fb.getMaxDownload()
                    val targets = FastbootFlasher.resolvePartitions(fb, item.partition, slot)
                    for ((ti, target) in targets.withIndex()) {
                        addLog("[" + (n + 1) + "/" + chosen.size + "] " + item.file.name + " -> " + target + " (" + formatSize(src.size) + ")")
                        fb = FastbootFlasher.flash(
                            fb, target, src, maxDl, s.cancel,
                            { d, t ->
                                val part = if (t > 0) (ti + d.toFloat() / t) / targets.size else 0f
                                postByteProgress(d, t, (n + part) / chosen.size, "Flashing $target")
                            },
                            { msg -> addLog(msg) },
                            { s.reconnectFastboot(60_000L) }
                        )
                    }
                }
            }
            addLog("All selected images flashed.")
        }
    }

    fun startImageFlash() {
        val uri = imageUri
        if (uri == null) {
            addLog("Select an image file first")
            return
        }
        val part = flashPartition.trim()
        val mode = flashMode
        val noVerity = disableVerity
        val noVerify = disableVerification
        if (part.isEmpty() && mode != FlashMode.BOOT_ONLY) {
            addLog("Enter the target partition (for example boot)")
            return
        }
        launchOp("Flash $imageName", foreground = true) { s ->
            var fb = s.fastboot(0L)
            UriImageSource(app.contentResolver, uri).use { rawSrc ->
                if (mode == FlashMode.BOOT_ONLY) {
                    addLog("Booting " + imageName + " once (nothing is written)")
                    FastbootFlasher.bootImage(fb, rawSrc, s.cancel) { d, t ->
                        postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Sending image")
                    }
                } else {
                    val isVbmeta = part.lowercase().contains("vbmeta")
                    val src: ImageSource = if (isVbmeta && (noVerity || noVerify)) {
                        val patched = VbmetaPatchImageSource(rawSrc, noVerity, noVerify)
                        if (patched.wasPatched) addLog("Patched AVB0 vbmeta flags in memory")
                        patched
                    } else {
                        rawSrc
                    }
                    val slot = slotOf(mode)
                    fb = FastbootFlasher.ensureFastbootdFor(fb, part, { msg -> addLog(msg) }) {
                        s.reconnectFastboot(120_000L)
                    }
                    val targets = FastbootFlasher.resolvePartitions(fb, part, slot)
                    val maxDl = fb.getMaxDownload()
                    for ((ti, target) in targets.withIndex()) {
                        addLog("Flashing " + imageName + " -> " + target + " (" + formatSize(src.size) + ")")
                        fb = FastbootFlasher.flash(
                            fb, target, src, maxDl, s.cancel,
                            { d, t ->
                                val p = if (t > 0) (ti + d.toFloat() / t) / targets.size else 0f
                                postByteProgress(d, t, p, "Flashing $target")
                            },
                            { msg -> addLog(msg) },
                            { s.reconnectFastboot(60_000L) }
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- script flash (.bat / .sh + images folder)

    fun pickScript(uri: Uri) {
        autoPlan = false
        scriptName = queryName(uri)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stream = app.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the script")
                val bytes = stream.use { it.readBytes() }
                if (bytes.size > 2 * 1024 * 1024) throw IOException("That file is too large to be a flash script")
                val text = String(bytes, Charsets.UTF_8)
                val ext = scriptName.substringAfterLast('.', "").lowercase()
                val isBat = ext == "bat" || ext == "cmd" || (ext != "sh" && text.contains("%~dp0"))
                parsedSteps = FlashScriptParser.parse(text, isBat)
                val guards = FlashScriptParser.extractGuards(text)
                withContext(Dispatchers.Main) {
                    scriptGuards = guards
                    rebuildPlan()
                }
                val flashCount = parsedSteps.count { it !is SkippedStep }
                addLog("Script loaded: " + scriptName + " - " + flashCount + " actions found")
                if (guards.expectedProducts.isNotEmpty()) {
                    addLog("Script target codename(s): " + guards.expectedProducts.joinToString(", "))
                }
                if (guards.expectedAnti != null) {
                    addLog("Script anti-rollback version: " + guards.expectedAnti)
                }
            } catch (e: Exception) {
                addLog("Could not read the script: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun pickFolder(uri: Uri) {
        folderName = DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':').substringAfterLast('/')
            .ifEmpty { "folder" }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val files = TreeIndex.scan(app.contentResolver, uri)
                treeFiles = files
                withContext(Dispatchers.Main) {
                    treeFileCount = files.size
                    if (scriptName.isEmpty() || autoPlan) {
                        parsedSteps = autoSteps(files)
                        autoPlan = true
                        scriptName = "Auto plan (no script)"
                    }
                    rebuildPlan()
                }
                addLog("Folder scanned: " + files.size + " files")
                if (autoPlan) addLog("No script picked - built a plan from the file names: " + parsedSteps.count { it !is SkippedStep } + " actions")
            } catch (e: Exception) {
                addLog("Could not read the folder: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    /** A fastboot ROM package (.zip): the images and, if present, the flash script are read from inside the zip. */
    fun pickRomZip(uri: Uri) {
        val name = queryName(uri)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val entries = UriImageSource(app.contentResolver, uri).use { src ->
                    if (!ZipSupport.isZip(src)) throw IOException("That file is not a .zip")
                    ZipSupport.list(src)
                }
                val files = entries.map { e -> TreeFile(e.name, e.name.substringAfterLast('/'), uri, e.size, e) }
                val lowerNames = entries.map { it.name.lowercase() }
                if (lowerNames.any { it.endsWith("payload.bin") }) {
                    addLog("This zip is an OTA package (payload.bin). Use the Sideload tab for it.")
                }
                val scriptEntry = pickScriptEntry(entries)
                var steps: List<ScriptStep>
                var label: String
                var guards = ScriptGuards(emptyList(), null)
                if (scriptEntry != null) {
                    val bytes = UriImageSource(app.contentResolver, uri).use { src ->
                        ZipSupport.readSmall(src, scriptEntry, app.cacheDir)
                    }
                    val text = String(bytes, Charsets.UTF_8)
                    val ext = scriptEntry.name.substringAfterLast('.', "").lowercase()
                    val isBat = ext == "bat" || ext == "cmd" || (ext != "sh" && text.contains("%~dp0"))
                    steps = FlashScriptParser.parse(text, isBat)
                    guards = FlashScriptParser.extractGuards(text)
                    label = scriptEntry.name.substringAfterLast('/')
                } else {
                    steps = autoSteps(files)
                    label = "auto plan (no script in zip)"
                }
                treeFiles = files
                parsedSteps = steps
                withContext(Dispatchers.Main) {
                    autoPlan = false
                    folderName = name
                    treeFileCount = files.size
                    scriptName = label
                    scriptGuards = guards
                    rebuildPlan()
                }
                addLog("ROM zip loaded: " + name + " - " + files.size + " files, " + steps.count { it !is SkippedStep } + " actions (" + label + ")")
            } catch (e: Exception) {
                addLog("Could not read the zip: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    private fun pickScriptEntry(entries: List<ZipEntryRef>): ZipEntryRef? {
        val scripts = entries.filter {
            val n = it.name.lowercase().substringAfterLast('/')
            (n.endsWith(".sh") || n.endsWith(".bat")) && n.contains("flash")
        }
        if (scripts.isEmpty()) return null
        fun score(e: ZipEntryRef): Int {
            val n = e.name.lowercase().substringAfterLast('/')
            var sc = 0
            if (n.startsWith("flash_all")) sc += 10
            if (n.contains("lock")) sc -= 20
            if (n.contains("except") || n.contains("storage") || n.contains("keep")) sc -= 3
            if (n.endsWith(".sh")) sc += 1
            return sc
        }
        return scripts.maxByOrNull { score(it) }
    }

    /** Builds a flash plan from image names when the zip has no script. */
    private fun autoSteps(files: List<TreeFile>): List<ScriptStep> {
        val picked = ArrayList<Pair<String, TreeFile>>()
        for (f in files) {
            if (!PartitionGuess.isFlashable(f.name)) continue
            val g = PartitionGuess.guessOrName(f.name) ?: continue
            picked.add(Pair(g, f))
        }
        picked.sortBy { PartitionGuess.order(it.first) }
        val out = ArrayList<ScriptStep>()
        for ((part, f) in picked) out.add(FbFlash(part, f.relPath, null, "flash $part ${f.relPath}"))
        if (out.isNotEmpty()) out.add(FbReboot("", "fastboot reboot"))
        return out
    }

    private fun rebuildPlan() {
        if (!busy) clearSteps()
        val haveFolder = treeFiles.isNotEmpty()
        steps = parsedSteps.map { st ->
            val token = fileTokenOf(st)
            val r = if (token != null && haveFolder) TreeIndex.resolveEx(treeFiles, token) else null
            val f = r?.file
            StepView(st, f, token != null && haveFolder && f == null, r != null && f != null && r.approx)
        }
    }

    /** Why a step will not run with the current switches, or null if it will run. */
    fun skipReason(v: StepView): String? {
        if (v.step is SkippedStep) return "not supported"
        if (keepData && isWipeStep(v.step)) return "keeps your data"
        if (skipLock && isLockStep(v.step)) return "lock/unlock skipped"
        return null
    }

    fun missingFiles(): List<String> {
        return steps.filter { it.missing && skipReason(it) == null }.mapNotNull { fileTokenOf(it.step) }
    }

    /** Returns a red-alert warning if the connected fastboot device mismatches the script's codename or ARB level. */
    fun scriptGuardWarning(): String? {
        val inFastboot = info.state == "bootloader" || info.state == "fastbootd"
        if (!inFastboot) return null
        val alerts = ArrayList<String>()
        val devProd = info.model.trim()
        if (devProd.isNotEmpty() && scriptGuards.expectedProducts.isNotEmpty()) {
            val matched = scriptGuards.expectedProducts.any {
                devProd.equals(it, ignoreCase = true) || devProd.startsWith(it, ignoreCase = true)
            }
            if (!matched) {
                alerts.add(
                    "DEVICE MISMATCH: Script expects ${scriptGuards.expectedProducts.joinToString("/")} " +
                        "but connected phone is \"$devProd\"! Flashing the wrong ROM can hard-brick the phone."
                )
            }
        }
        val devAnti = deviceAnti
        val romAnti = scriptGuards.expectedAnti
        if (devAnti != null && romAnti != null && devAnti > romAnti) {
            alerts.add(
                "ANTI-ROLLBACK DANGER: Device ARB is $devAnti, ROM script ARB is $romAnti. " +
                    "Downgrading anti-rollback version can permanently brick Xiaomi/Redmi devices!"
            )
        }
        return if (alerts.isEmpty()) null else alerts.joinToString("\n\n")
    }

    fun startScriptFlash() {
        if (steps.isEmpty()) {
            addLog("Select a flash script first")
            return
        }
        if (treeFiles.isEmpty()) {
            addLog("Select the images folder first")
            return
        }
        val missing = missingFiles()
        if (missing.isNotEmpty() && !skipMissing) {
            addLog("These files are missing in the selected folder: " + missing.joinToString(", "))
            return
        }
        if (missing.isNotEmpty()) addLog("Skipping " + missing.size + " action(s) with missing files: " + missing.joinToString(", "))
        val items = steps.filter { !(skipMissing && it.missing && skipReason(it) == null) }.map { PlanItem(it.step, it.file) }
        val keep = keepData
        val noLock = skipLock
        if (busy) { addLog("Another operation is still running"); return }
        initSteps(items.map { describeStep(it.step) })
        launchOp("Flash script $scriptName", foreground = true) { s ->
            ScriptExecutor(s, s.cancel).run(items, keep, noLock)
        }
    }

    // ---------------------------------------------------------------- sideload

    fun pickSideload(uri: Uri) {
        sideloadUri = uri
        sideloadName = queryName(uri)
        viewModelScope.launch(Dispatchers.IO) {
            val sz = try {
                UriImageSource(app.contentResolver, uri).use { it.size }
            } catch (e: Exception) {
                0L
            }
            onMain { sideloadSize = sz }
        }
    }

    fun startSideload() {
        val uri = sideloadUri
        if (uri == null) {
            addLog("Select a ROM zip first")
            return
        }
        launchOp("ADB sideload $sideloadName", foreground = true) { s ->
            val c = s.adb(0L)
            if (c.state != "sideload") {
                addLog("Device state is '" + c.state + "'. In recovery choose: Apply update > Apply from ADB, then try again if this fails.")
            }
            UriImageSource(app.contentResolver, uri).use { src ->
                addLog("Sending " + formatSize(src.size) + " to the recovery")
                c.sideload(src) { d, t ->
                    val pct = if (t > 0) d * 100 / t else 0L
                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Sideloading $pct%")
                }
            }
            addLog("Transfer finished. Follow the recovery screen on the phone.")
        }
    }

    // ---------------------------------------------------------------- Hash Verifier (SHA-256 / MD5)

    fun computeHash(uri: Uri) {
        val name = queryName(uri)
        hashFileName = name
        fileHashes = null
        launchOp("Verify hash: $name", foreground = true) { s ->
            UriImageSource(app.contentResolver, uri).use { src ->
                val h = HashUtil.compute(src, s.cancel) { d, t ->
                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Hashing $name")
                }
                withContext(Dispatchers.Main) {
                    fileHashes = h
                    showHashDialog = true
                }
                addLog("SHA-256 ($name): ${h.sha256}")
                addLog("MD5 ($name): ${h.md5}")
            }
        }
    }

    // ---------------------------------------------------------------- OTA payload.bin Extractor

    fun pickPayload(uri: Uri) {
        val name = queryName(uri)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var entryRef: ZipEntryRef? = null
                val manifest = UriImageSource(app.contentResolver, uri).use { src ->
                    if (PayloadExtractor.isPayload(src)) {
                        PayloadExtractor.parseManifest(src)
                    } else if (ZipSupport.isZip(src)) {
                        val entries = ZipSupport.list(src)
                        val pe = entries.firstOrNull { it.name.lowercase().endsWith("payload.bin") }
                            ?: throw IOException("No payload.bin found inside $name")
                        if (pe.method != 0) {
                            throw IOException("payload.bin inside this zip is compressed (method ${pe.method}). Extract payload.bin first.")
                        }
                        entryRef = pe
                        val base = UriImageSource(app.contentResolver, uri)
                        val slice = try {
                            ZipSupport.open(base, pe, app.cacheDir, {}, { _, _ -> })
                        } catch (t: Throwable) {
                            base.close()
                            throw t
                        }
                        slice.use { PayloadExtractor.parseManifest(it) }
                    } else {
                        throw IOException("Select an OTA .zip containing payload.bin, or a payload.bin file")
                    }
                }
                withContext(Dispatchers.Main) {
                    payloadUri = uri
                    payloadName = name
                    payloadZipEntry = entryRef
                    payloadManifest = manifest
                }
                addLog("Payload loaded: $name - ${manifest.partitions.size} partitions found")
            } catch (e: Exception) {
                addLog("Could not read payload: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun clearPayload() {
        payloadUri = null
        payloadName = ""
        payloadZipEntry = null
        payloadManifest = null
    }

    private fun openPayloadSource(uri: Uri, entry: ZipEntryRef?): ImageSource {
        val base = UriImageSource(app.contentResolver, uri)
        if (entry == null) return base
        return ZipSupport.open(base, entry, app.cacheDir, {}, { _, _ -> })
    }

    fun extractPayloadPartition(part: PayloadPartition, outUri: Uri) {
        val uri = payloadUri ?: return
        val manifest = payloadManifest ?: return
        val entry = payloadZipEntry
        launchOp("Extract ${part.name}.img", foreground = true) { s ->
            val tmp = File.createTempFile("fairy_pl_", ".img", app.cacheDir)
            try {
                openPayloadSource(uri, entry).use { src ->
                    addLog("Extracting ${part.name}.img (${formatSize(part.size)}) from $payloadName...")
                    PayloadExtractor.extractToFile(src, manifest, part, tmp, s.cancel) { d, t ->
                        postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Extracting ${part.name}.img")
                    }
                }
                postProgress(-1f, "Saving ${part.name}.img...")
                val os = app.contentResolver.openOutputStream(outUri)
                    ?: throw IOException("Cannot write destination file")
                os.use { PayloadExtractor.copyFileToStream(tmp, it, s.cancel) }
                addLog("Extracted and SHA-256 verified: ${part.name}.img")
            } finally {
                tmp.delete()
            }
        }
    }

    fun flashPayloadPartition(part: PayloadPartition, mode: FlashMode = FlashMode.NORMAL) {
        val uri = payloadUri ?: return
        val manifest = payloadManifest ?: return
        val entry = payloadZipEntry
        launchOp("Extract & flash ${part.name}", foreground = true) { s ->
            val tmp = File.createTempFile("fairy_pl_", ".img", app.cacheDir)
            try {
                openPayloadSource(uri, entry).use { src ->
                    addLog("Extracting ${part.name}.img (${formatSize(part.size)})...")
                    PayloadExtractor.extractToFile(src, manifest, part, tmp, s.cancel) { d, t ->
                        postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Extracting ${part.name}")
                    }
                }
                TempFileImageSource(tmp, null).use { imgSrc ->
                    s.closeFastboot()
                    var fb = s.fastboot(15_000L)
                    fb = FastbootFlasher.ensureFastbootdFor(fb, part.name, { msg -> addLog(msg) }) {
                        s.reconnectFastboot(120_000L)
                    }
                    val slot = slotOf(mode)
                    val targets = FastbootFlasher.resolvePartitions(fb, part.name, slot)
                    val maxDl = fb.getMaxDownload()
                    for ((ti, target) in targets.withIndex()) {
                        addLog("Flashing ${part.name}.img -> $target (${formatSize(imgSrc.size)})")
                        fb = FastbootFlasher.flash(
                            fb, target, imgSrc, maxDl, s.cancel,
                            { d, t ->
                                val p = if (t > 0) (ti + d.toFloat() / t) / targets.size else 0f
                                postByteProgress(d, t, p, "Flashing $target")
                            },
                            { msg -> addLog(msg) },
                            { s.reconnectFastboot(60_000L) }
                        )
                    }
                }
            } finally {
                tmp.delete()
            }
        }
    }

    // ---------------------------------------------------------------- One-Tap GSI Flash Wizard

    fun pickGsiImage(uri: Uri) {
        gsiImageUri = uri
        gsiImageName = queryName(uri)
    }

    fun pickGsiVbmeta(uri: Uri) {
        gsiVbmetaUri = uri
        gsiVbmetaName = queryName(uri)
    }

    fun clearGsiVbmeta() {
        gsiVbmetaUri = null
        gsiVbmetaName = ""
    }

    fun startGsiFlash() {
        val gsiUri = gsiImageUri
        if (gsiUri == null) {
            addLog("Select a GSI system image (.img or .zip) first")
            return
        }
        if (busy) {
            addLog("Another operation is still running")
            return
        }
        val vbUri = gsiVbmetaUri
        val autoFbd = gsiAutoFastbootd
        val delProd = gsiDeleteProduct
        val wipe = gsiWipeData
        val reboot = gsiRebootAfter

        val labels = ArrayList<String>()
        if (autoFbd) labels.add("Switch to FastbootD")
        if (delProd) labels.add("Delete product logical partition (free super space)")
        if (vbUri != null) labels.add("Flash vbmeta (--disable-verity --disable-verification)")
        labels.add("Flash GSI ($gsiImageName) -> system")
        if (wipe) labels.add("Wipe userdata & metadata")
        if (reboot) labels.add("Reboot to system")

        initSteps(labels)

        launchOp("GSI Flash Wizard ($gsiImageName)", foreground = true) { s ->
            var idx = 0
            fun markRun() = setStep(idx, 1, "")
            fun markDone(msg: String = "") { setStep(idx, 2, msg); idx++ }

            try {
                var fb = s.fastboot(0L)
                if (autoFbd) {
                    markRun()
                    if (!fb.isUserspace()) {
                        addLog("Rebooting to FastbootD...")
                        fb.reboot("fastboot")
                        fb = s.reconnectFastboot(120_000L)
                        if (!fb.isUserspace()) throw FastbootException("Device did not enter FastbootD mode")
                    }
                    markDone()
                }
                if (delProd) {
                    markRun()
                    val slot = fb.currentSlot()
                    val prodTargets = if (slot != null) listOf("product_$slot", "product") else listOf("product")
                    var deleted = false
                    for (pt in prodTargets) {
                        try {
                            fb.command("delete-logical-partition:$pt", 60_000L)
                            addLog("Deleted logical partition $pt")
                            deleted = true
                            break
                        } catch (e: FastbootException) {
                            addLog("note: delete-logical-partition:$pt -> ${e.message}")
                        }
                    }
                    markDone(if (deleted) "" else "already absent")
                }
                if (vbUri != null) {
                    markRun()
                    UriImageSource(app.contentResolver, vbUri).use { rawVb ->
                        val patched = VbmetaPatchImageSource(rawVb, disableVerity = true, disableVerification = true)
                        if (patched.wasPatched) addLog("Patched AVB0 flags (--disable-verity --disable-verification)")
                        val targets = FastbootFlasher.resolvePartitions(fb, "vbmeta", null)
                        val maxDl = fb.getMaxDownload()
                        for (t in targets) {
                            addLog("Flashing $gsiVbmetaName -> $t")
                            fb = FastbootFlasher.flash(
                                fb, t, patched, maxDl, s.cancel,
                                { d, tot -> postByteProgress(d, tot, if (tot > 0) d.toFloat() / tot else -1f, "Flashing $t") },
                                { msg -> addLog(msg) },
                                { s.reconnectFastboot(60_000L) }
                            )
                        }
                    }
                    markDone()
                }
                // Flash GSI image (supports plain .img or .img inside a .zip)
                markRun()
                val gsiSource: ImageSource = run {
                    val base = UriImageSource(app.contentResolver, gsiUri)
                    try {
                        if (ZipSupport.isZip(base)) {
                            val entries = ZipSupport.list(base)
                            val imgEntry = entries.filter { it.name.lowercase().endsWith(".img") }.maxByOrNull { it.size }
                            if (imgEntry != null) {
                                addLog("Unpacking ${imgEntry.name.substringAfterLast('/')} from $gsiImageName...")
                                ZipSupport.open(base, imgEntry, app.cacheDir, { s.cancel.check() }) { d, t ->
                                    postByteProgress(d, t, if (t > 0) d.toFloat() / t else -1f, "Unpacking GSI")
                                }
                            } else {
                                base.close()
                                throw IOException("No .img file found inside $gsiImageName")
                            }
                        } else {
                            base
                        }
                    } catch (t: Throwable) {
                        base.close()
                        throw t
                    }
                }
                gsiSource.use { src ->
                    s.closeFastboot()
                    fb = s.fastboot(15_000L)
                    fb = FastbootFlasher.ensureFastbootdFor(fb, "system", { msg -> addLog(msg) }) {
                        s.reconnectFastboot(120_000L)
                    }
                    val targets = FastbootFlasher.resolvePartitions(fb, "system", null)
                    val maxDl = fb.getMaxDownload()
                    for ((ti, target) in targets.withIndex()) {
                        addLog("Flashing GSI -> $target (${formatSize(src.size)})")
                        fb = FastbootFlasher.flash(
                            fb, target, src, maxDl, s.cancel,
                            { d, tot ->
                                val p = if (tot > 0) (ti + d.toFloat() / tot) / targets.size else 0f
                                postByteProgress(d, tot, p, "Flashing GSI ($target)")
                            },
                            { msg -> addLog(msg) },
                            { s.reconnectFastboot(60_000L) }
                        )
                    }
                }
                markDone()

                if (wipe) {
                    markRun()
                    for (p in listOf("userdata", "metadata")) {
                        for (t in FastbootFlasher.resolvePartitions(fb, p, null)) {
                            try {
                                addLog("Erasing $t")
                                fb.command("erase:$t", 600_000L)
                            } catch (e: FastbootException) {
                                addLog("warning: erase $t failed: ${e.message}")
                            }
                        }
                    }
                    markDone()
                }
                if (reboot) {
                    markRun()
                    fb.reboot("")
                    markDone()
                }
                addLog("GSI Flash Wizard completed!")
            } catch (e: Throwable) {
                if (e !is StopRequestedException) {
                    setStep(idx, 3, e.message ?: e.javaClass.simpleName)
                }
                throw e
            }
        }
    }

    // ---------------------------------------------------------------- misc

    private fun queryName(uri: Uri): String {
        try {
            val cursor = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null) {
                cursor.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getString(0)
                        if (n != null) return n
                    }
                }
            }
        } catch (e: Exception) {
            // fall through
        }
        return uri.lastPathSegment ?: "file"
    }

    companion object {
        const val ACTION_PERMISSION = "com.fairyteam.fairyflasherx.USB_PERMISSION"
    }
}
