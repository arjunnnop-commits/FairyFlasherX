package com.fairyteam.fairyflasherx

import java.util.Locale

fun formatSize(bytes: Long): String {
    if (bytes < 0) return "-"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatDuration(seconds: Long): String {
    if (seconds < 0) return ""
    if (seconds < 60) return "${seconds}s"
    val m = seconds / 60
    val s = seconds % 60
    if (m < 60) return if (s > 0) "${m}m ${s}s" else "${m}m"
    val h = m / 60
    val rm = m % 60
    return "${h}h ${rm}m"
}

/**
 * Tracks smoothed transfer throughput (bytes/sec) and remaining ETA over a sliding time window.
 * Thread-safe enough for single-producer progress callbacks.
 */
class TransferMeter {
    private var startMs = 0L
    private var lastSampleMs = 0L
    private var lastSampleBytes = 0L
    private var emaBytesPerSec = 0.0
    private var lastTotal = -1L

    fun reset() {
        startMs = 0L
        lastSampleMs = 0L
        lastSampleBytes = 0L
        emaBytesPerSec = 0.0
        lastTotal = -1L
    }

    /** Records progress and returns a concise `"24.6 MB/s • 1m 12s left"` suffix, or `""` until warmed up. */
    fun format(doneBytes: Long, totalBytes: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (doneBytes <= 0L) return ""
        if (startMs == 0L || doneBytes < lastSampleBytes || (totalBytes > 0L && totalBytes != lastTotal)) {
            startMs = nowMs
            lastSampleMs = nowMs
            lastSampleBytes = doneBytes
            emaBytesPerSec = 0.0
            lastTotal = totalBytes
            return ""
        }
        val dt = nowMs - lastSampleMs
        if (dt >= 350L) {
            val instant = (doneBytes - lastSampleBytes) * 1000.0 / dt
            emaBytesPerSec = if (emaBytesPerSec <= 0.0) instant else (0.35 * instant + 0.65 * emaBytesPerSec)
            lastSampleMs = nowMs
            lastSampleBytes = doneBytes
        } else if (emaBytesPerSec <= 0.0 && nowMs - startMs >= 350L) {
            emaBytesPerSec = doneBytes * 1000.0 / (nowMs - startMs)
        }
        val rate = emaBytesPerSec
        if (rate < 1024.0) return ""
        val speedStr = formatSize(rate.toLong()) + "/s"
        if (totalBytes <= doneBytes) return speedStr
        val etaSec = ((totalBytes - doneBytes) / rate).toLong().coerceAtLeast(1L)
        return "$speedStr  •  ${formatDuration(etaSec)} left"
    }
}
