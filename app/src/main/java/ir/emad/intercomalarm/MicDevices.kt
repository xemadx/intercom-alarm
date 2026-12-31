package ir.emad.intercomalarm

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build

enum class MicSource { AUTO, PHONE, BLUETOOTH, WIRED }

/** Pure selection logic (unit-testable) over (type, name) pairs. */
object MicChoice {
    // AudioDeviceInfo type values (raw ints avoid API-level constant issues)
    const val TYPE_BUILTIN_MIC = 15
    const val TYPE_WIRED_HEADSET = 3
    const val TYPE_BLUETOOTH_SCO = 7
    const val TYPE_USB_HEADSET = 22
    const val TYPE_BLE_HEADSET = 26

    fun isBluetooth(type: Int) = type == TYPE_BLUETOOTH_SCO || type == TYPE_BLE_HEADSET
    fun isWired(type: Int) = type == TYPE_WIRED_HEADSET || type == TYPE_USB_HEADSET

    /**
     * Index of the chosen input device, or -1. AUTO prefers Bluetooth, then
     * wired, then phone mic (headset taped under the intercom wins).
     * Explicit BLUETOOTH/WIRED return -1 when absent so caller can fall back
     * loudly instead of silently listening to the wrong mic.
     */
    fun choose(types: List<Int>, source: MicSource): Int = when (source) {
        MicSource.BLUETOOTH -> types.indexOfFirst { isBluetooth(it) }
        MicSource.WIRED -> types.indexOfFirst { isWired(it) }
        MicSource.PHONE -> types.indexOfFirst { it == TYPE_BUILTIN_MIC }
        MicSource.AUTO -> listOf(
            types.indexOfFirst { isBluetooth(it) },
            types.indexOfFirst { isWired(it) },
            types.indexOfFirst { it == TYPE_BUILTIN_MIC }
        ).firstOrNull { it >= 0 } ?: if (types.isEmpty()) -1 else 0
    }

    fun label(source: MicSource): String = when (source) {
        MicSource.AUTO -> "خودکار"
        MicSource.PHONE -> "میکروفون گوشی"
        MicSource.BLUETOOTH -> "هندزفری بلوتوثی"
        MicSource.WIRED -> "هندزفری سیمی"
    }
}

/** Android glue: enumerate inputs, route Bluetooth SCO, set preferred device. */
object MicDevices {
    data class Resolved(val device: AudioDeviceInfo?, val displayName: String, val fellBack: Boolean)

    fun inputDevices(ctx: Context): List<AudioDeviceInfo> {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.isSource }
    }

    fun resolve(ctx: Context, source: MicSource): Resolved {
        val devices = inputDevices(ctx)
        val idx = MicChoice.choose(devices.map { it.type }, source)
        if (idx >= 0) {
            val d = devices[idx]
            val kind = when {
                MicChoice.isBluetooth(d.type) -> "🎧 بلوتوثی"
                MicChoice.isWired(d.type) -> "🎧 سیمی"
                d.type == MicChoice.TYPE_BUILTIN_MIC -> "📱 گوشی"
                else -> "🎤"
            }
            val name = d.productName?.toString()?.takeIf { it.isNotBlank() } ?: ""
            return Resolved(d, "$kind $name".trim(), fellBack = false)
        }
        // explicit source missing -> fall back to phone mic, but say so clearly
        val phoneIdx = MicChoice.choose(devices.map { it.type }, MicSource.PHONE)
        val phone = devices.getOrNull(phoneIdx)
        return Resolved(
            phone,
            "⚠️ ${MicChoice.label(source)} پیدا نشد — فعلاً میکروفون گوشی",
            fellBack = true
        )
    }

    /**
     * Route audio to a Bluetooth headset mic. SCO is narrowband (often 8 kHz)
     * and takes a moment to connect; call before startRecording and wait.
     * Returns true if SCO/communication routing was requested.
     */
    fun startBluetoothRoute(ctx: Context, device: AudioDeviceInfo?): Boolean {
        if (device == null || !MicChoice.isBluetooth(device.type)) return false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return try {
            if (Build.VERSION.SDK_INT >= 31) {
                am.setCommunicationDevice(device)
            } else {
                @Suppress("DEPRECATION") am.startBluetoothSco()
                @Suppress("DEPRECATION") am.isBluetoothScoOn = true
            }
            true
        } catch (_: Exception) { false }
    }

    fun stopBluetoothRoute(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION") am.isBluetoothScoOn = false
                @Suppress("DEPRECATION") am.stopBluetoothSco()
            }
        } catch (_: Exception) {}
    }

    fun applyPreferred(rec: AudioRecord, device: AudioDeviceInfo?) {
        if (device != null && Build.VERSION.SDK_INT >= 23) {
            try { rec.preferredDevice = device } catch (_: Exception) {}
        }
    }
}

enum class AlarmOutput { SPEAKER, BLUETOOTH, BOTH }

/** Alarm output routing choice: phone loudspeaker (default), Bluetooth headset, or both. */
object SpeakerChoice {
    const val TYPE_BUILTIN_SPEAKER = 2
    const val TYPE_BUILTIN_EARPIECE = 1
    const val TYPE_BLUETOOTH_SCO = 7
    const val TYPE_BLUETOOTH_A2DP = 8
    const val TYPE_BLE_HEADSET = 26
    fun choose(types: List<Int>): Int = types.indexOfFirst { it == TYPE_BUILTIN_SPEAKER }
    fun chooseBluetooth(types: List<Int>): Int = types.indexOfFirst {
        it == TYPE_BLUETOOTH_A2DP || it == TYPE_BLUETOOTH_SCO || it == TYPE_BLE_HEADSET
    }
    /** Indices of output devices to play the alarm on for [output]. */
    fun chooseOutputs(types: List<Int>, output: AlarmOutput): List<Int> {
        val speaker = choose(types); val bt = chooseBluetooth(types)
        return when (output) {
            AlarmOutput.SPEAKER -> listOfNotNull(speaker.takeIf { it >= 0 })
            // Bluetooth chosen but absent -> speaker, so the alarm is never silent
            AlarmOutput.BLUETOOTH -> listOfNotNull((if (bt >= 0) bt else speaker).takeIf { it >= 0 })
            AlarmOutput.BOTH -> listOf(speaker, bt).filter { it >= 0 }.distinct()
                .ifEmpty { emptyList() }
        }
    }
    fun label(output: AlarmOutput): String = when (output) {
        AlarmOutput.SPEAKER -> "بلندگوی گوشی"
        AlarmOutput.BLUETOOTH -> "هندزفری بلوتوثی"
        AlarmOutput.BOTH -> "هر دو"
    }
}
