package com.fairyteam.fairyflasherx

import android.app.Notification
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle

/**
 * Pure-Kotlin builder for Xiaomi HyperOS Super Island / Focus Notification extras
 * (`miui.focus.param`, `miui.focus.pics`, `miui.focus.actions`).
 *
 * Uses the native non-music Progress / Activity template (circular progress ring in the compact
 * capsule + linear flashing progress bar and Stop button when expanded).
 */
object HyperIslandPayload {

    const val EXTRA_PARAM = "miui.focus.param"
    const val EXTRA_PICS = "miui.focus.pics"
    const val EXTRA_ACTIONS = "miui.focus.actions"

    private const val PIC_KEY_FLASH = "miui.focus.pic_flash_icon"
    private const val ACTION_KEY_STOP = "miui.focus.action_stop"

    /** Returns true on Xiaomi / Redmi / POCO HyperOS devices. */
    fun isHyperOsDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty()
        val b = Build.BRAND.orEmpty()
        if (m.equals("Xiaomi", ignoreCase = true) ||
            b.equals("Xiaomi", ignoreCase = true) ||
            b.equals("Redmi", ignoreCase = true) ||
            b.equals("POCO", ignoreCase = true)
        ) {
            return true
        }
        return try {
            val sp = Class.forName("android.os.SystemProperties")
            val get = sp.getMethod("get", String::class.java, String::class.java)
            val osName = (get.invoke(null, "ro.mi.os.version.name", "") as? String).orEmpty()
            osName.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Builds the compact `miui.focus.param` JSON string for a non-music flashing progress capsule.
     *
     * @param title Active operation / exact partition (e.g. `Flashing system`).
     * @param subtitle Live speed / ETA / status line.
     * @param percent Progress in `0..100`, or `< 0` when indeterminate.
     * @param firstFloat True only on the initial notification so the island blooms once without
     *   re-floating on every progress tick.
     */
    fun buildJsonParam(
        title: String,
        subtitle: String,
        percent: Int,
        firstFloat: Boolean = false
    ): String {
        val hasProgress = percent >= 0
        val pct = percent.coerceIn(0, 100)
        val cleanTitle = title.trim().ifEmpty { "Fairy Flasher X" }.take(40)
        val cleanSub = subtitle.trim().ifEmpty { "Flashing over USB OTG" }.take(56)
        val displayTitle = if (hasProgress) "$cleanTitle • $pct%" else cleanTitle

        val sb = StringBuilder(960)
        sb.append("{\"param_v2\":{")
        sb.append("\"protocol\":3,")
        sb.append("\"business\":\"fairy_flash\",")
        sb.append("\"updatable\":true,")
        sb.append("\"ticker\":").append(q(displayTitle)).append(',')
        sb.append("\"enableFloat\":false,")
        sb.append("\"isShowNotification\":true,")
        sb.append("\"islandFirstFloat\":").append(firstFloat).append(',')

        // HyperOS Super Island pill & expanded island layout
        sb.append("\"param_island\":{")
        sb.append("\"islandProperty\":1,")
        sb.append("\"islandPriority\":2,")
        sb.append("\"islandOrder\":false,")
        sb.append("\"dismissIsland\":false,")
        sb.append("\"maxSize\":false,")
        sb.append("\"needCloseAnimation\":true,")
        sb.append("\"highlightColor\":\"#00D4FF\",")

        // Compact capsule around punch-hole
        sb.append("\"smallIslandArea\":{")
        if (hasProgress) {
            sb.append("\"combinePicInfo\":{")
            sb.append("\"picInfo\":{\"type\":1,\"pic\":\"").append(PIC_KEY_FLASH).append("\"},")
            sb.append("\"progressInfo\":{\"progress\":").append(pct)
                .append(",\"colorReach\":\"#00D4FF\",\"colorUnReach\":\"#33FFFFFF\",\"isCCW\":false}")
            sb.append('}')
        } else {
            sb.append("\"picInfo\":{\"type\":1,\"pic\":\"").append(PIC_KEY_FLASH).append("\"}")
        }
        sb.append("},")

        // Expanded Super Island capsule
        sb.append("\"bigIslandArea\":{")
        sb.append("\"imageTextInfoLeft\":{")
        sb.append("\"type\":1,")
        sb.append("\"picInfo\":{\"type\":1,\"pic\":\"").append(PIC_KEY_FLASH).append("\"},")
        sb.append("\"textInfo\":{\"title\":").append(q(cleanTitle))
            .append(",\"content\":").append(q(cleanSub))
            .append(",\"showHighlightColor\":false}")
        sb.append("},")
        if (hasProgress) {
            sb.append("\"progressTextInfo\":{")
            sb.append("\"progressInfo\":{\"progress\":").append(pct)
                .append(",\"colorReach\":\"#00D4FF\",\"colorUnReach\":\"#33FFFFFF\",\"isCCW\":false},")
            sb.append("\"textInfo\":{\"title\":").append(q("$pct%"))
                .append(",\"showHighlightColor\":true}")
            sb.append('}')
        } else {
            sb.append("\"textInfo\":{\"title\":\"Flashing\",\"showHighlightColor\":true}")
        }
        sb.append('}') // bigIslandArea
        sb.append("},") // param_island

        // Focus notification shade card
        sb.append("\"baseInfo\":{")
        sb.append("\"type\":1,")
        sb.append("\"title\":").append(q(displayTitle)).append(',')
        sb.append("\"content\":").append(q(cleanSub)).append(',')
        sb.append("\"picFunction\":\"").append(PIC_KEY_FLASH).append('"')
        sb.append("},")

        if (hasProgress) {
            sb.append("\"progressInfo\":{")
            sb.append("\"progress\":").append(pct).append(',')
            sb.append("\"colorProgress\":\"#00D4FF\",")
            sb.append("\"colorProgressEnd\":\"#38BDF8\"")
            sb.append("},")
        }

        sb.append("\"textButton\":[{")
        sb.append("\"type\":1,")
        sb.append("\"actionTitle\":\"Stop\",")
        sb.append("\"actionBgColor\":\"#FF3B30\",")
        sb.append("\"actionBgColorDark\":\"#FF453A\",")
        sb.append("\"actionTitleColor\":\"#FFFFFF\",")
        sb.append("\"actionTitleColorDark\":\"#FFFFFF\",")
        sb.append("\"actionIntentType\":1,")
        sb.append("\"actionIntent\":\"").append(ACTION_KEY_STOP).append("\",")
        sb.append("\"action\":\"").append(ACTION_KEY_STOP).append('"')
        sb.append("}]")

        sb.append("}}") // param_v2 + root
        return sb.toString()
    }

    /** Builds the HyperOS extras bundle (`miui.focus.param`, `miui.focus.pics`, `miui.focus.actions`). */
    fun buildExtras(
        title: String,
        subtitle: String,
        percent: Int,
        flashIcon: Icon,
        stopAction: Notification.Action,
        firstFloat: Boolean = false
    ): Bundle {
        val pics = Bundle().apply {
            putParcelable(PIC_KEY_FLASH, flashIcon)
        }
        val actions = Bundle().apply {
            putParcelable(ACTION_KEY_STOP, stopAction)
        }
        return Bundle().apply {
            putString(EXTRA_PARAM, buildJsonParam(title, subtitle, percent, firstFloat))
            putBundle(EXTRA_PICS, pics)
            putBundle(EXTRA_ACTIONS, actions)
        }
    }

    private fun q(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
