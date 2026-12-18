package ai.venice.goldeneyes

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Every control picks one of these. Sliders get their own softer tone. */
enum class SoundKind { CLICK, SLIDER, TOGGLE, OK, BAD, OPEN, CLOSE }

/** Screens call the current lambda, so the mute switch is only read in one place. */
val LocalSound = staticCompositionLocalOf<(SoundKind) -> Unit> { { _ -> } }

/**
 * Shared tap behaviour: a small lift on hover, a squash on press, and the
 * sound for that control. Kept here so every screen animates the same way.
 */
@Composable
fun rememberTap(kind: SoundKind = SoundKind.CLICK, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val held by src.collectIsPressedAsState()
    val over by src.collectIsHoveredAsState()
    val s by animateFloatAsState(
        if (held) 0.955f else if (over) 1.028f else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "tap"
    )
    val fire = LocalSound.current
    return Modifier
        .graphicsLayer { scaleX = s; scaleY = s }
        .hoverable(src)
        .clickable(interactionSource = src, indication = null) {
            fire(kind)
            onClick()
        }
}

/**
 * Synthesised in memory, so no asset ships and nothing is licensed.
 *
 * The click is two transients: a broadband snap for the switch, then a short
 * low body for the plastic. Both decay fast, which is what makes it read as a
 * mouse rather than a beep. Three voices per sound let rapid taps overlap
 * instead of cutting each other off.
 */
object Sounds {
    private const val RATE = 44_100
    private const val VOICES = 3

    private val cache = HashMap<SoundKind, Voice>()

    private fun edge(i: Int, n: Int, inMs: Int, outMs: Int): Double {
        var e = 1.0
        if (i < inMs) e = i.toDouble() / inMs
        val tail = n - i
        if (tail < outMs) e = minOf(e, tail.toDouble() / outMs)
        return e
    }

    private fun scale(v: Double, amp: Double): Short =
        (v * amp * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()

    private fun clickSamples(): ShortArray {
        val n = RATE * 46 / 1000
        val out = ShortArray(n)
        val rnd = Random(11)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val snap = (rnd.nextDouble() * 2 - 1) * exp(-t * 330.0) * 0.55
            val tick = sin(2 * PI * 3900.0 * t) * exp(-t * 640.0) * 0.30
            val body = sin(2 * PI * (840.0 - 950.0 * t) * t) * exp(-t * 128.0) * 0.34
            out[i] = scale((snap + tick + body) * edge(i, n, 50, 250), 0.62)
        }
        return out
    }

    private fun sliderSamples(): ShortArray {
        val n = RATE * 30 / 1000
        val out = ShortArray(n)
        val rnd = Random(23)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val grain = (rnd.nextDouble() * 2 - 1) * exp(-t * 520.0) * 0.22
            val tone = sin(2 * PI * 1180.0 * t) * exp(-t * 300.0) * 0.34
            val under = sin(2 * PI * 560.0 * t) * exp(-t * 150.0) * 0.18
            out[i] = scale((grain + tone + under) * edge(i, n, 40, 180), 0.45)
        }
        return out
    }

    private fun toggleSamples(): ShortArray {
        val n = RATE * 24 / 1000
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            out[i] = scale(sin(2 * PI * 1500.0 * t) * exp(-t * 400.0) * edge(i, n, 30, 140), 0.40)
        }
        return out
    }

    private fun okSamples(): ShortArray {
        val n = RATE * 130 / 1000
        val out = ShortArray(n)
        val half = n / 2
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val a = if (i < half) sin(2 * PI * 880.0 * t) * exp(-t * 22.0) else 0.0
            val b = if (i >= half) sin(2 * PI * 1320.0 * (t - half.toDouble() / RATE)) * exp(-t * 20.0) else 0.0
            out[i] = scale((a + b) * edge(i, n, 60, 400), 0.34)
        }
        return out
    }

    private fun badSamples(): ShortArray {
        val n = RATE * 150 / 1000
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val f = 700.0 - 270.0 * t
            out[i] = scale(sin(2 * PI * f * t) * exp(-t * 16.0) * edge(i, n, 60, 500), 0.36)
        }
        return out
    }

    private fun openSamples(): ShortArray {
        val n = RATE * 170 / 1000
        val out = ShortArray(n)
        val rnd = Random(31)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val rise = i.toDouble() / n
            val f = 380.0 + 900.0 * rise
            val air = (rnd.nextDouble() * 2 - 1) * rise * 0.16
            out[i] = scale((sin(2 * PI * f * t) * 0.28 + air) * edge(i, n, 90, 300), 0.32)
        }
        return out
    }

    private fun closeSamples(): ShortArray {
        val n = RATE * 170 / 1000
        val out = ShortArray(n)
        val rnd = Random(37)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val fall = 1.0 - i.toDouble() / n
            val f = 400.0 + 880.0 * fall
            val air = (rnd.nextDouble() * 2 - 1) * fall * 0.14
            out[i] = scale((sin(2 * PI * f * t) * 0.26 + air) * edge(i, n, 80, 320), 0.30)
        }
        return out
    }

    private fun render(kind: SoundKind): ShortArray = when (kind) {
        SoundKind.CLICK -> clickSamples()
        SoundKind.SLIDER -> sliderSamples()
        SoundKind.TOGGLE -> toggleSamples()
        SoundKind.OK -> okSamples()
        SoundKind.BAD -> badSamples()
        SoundKind.OPEN -> openSamples()
        SoundKind.CLOSE -> closeSamples()
    }

    private class Voice(private val data: ShortArray) {
        private val slots = arrayOfNulls<AudioTrack>(VOICES)
        private var next = 0

        private fun build(): AudioTrack {
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(data.size * 2)
                .build()
            t.write(data, 0, data.size)
            return t
        }

        /** Builds the first track ahead of the first click so it plays at once. */
        fun prime() {
            if (slots[0] == null) slots[0] = runCatching { build() }.getOrNull()
        }

        fun fire() {
            if (slots[0] == null) prime()
            val slot = slots[next] ?: runCatching { build() }.getOrNull()?.also { slots[next] = it } ?: return
            next = (next + 1) % slots.size
            runCatching {
                if (slot.playState == AudioTrack.PLAYSTATE_PLAYING) slot.stop()
                slot.reloadStaticData()
                slot.play()
            }
        }

        fun release() {
            for (s in slots) runCatching { s?.release() }
            slots.fill(null)
        }
    }

    @Synchronized
    fun play(ctx: Context, kind: SoundKind) {
        runCatching { cache.getOrPut(kind) { Voice(render(kind)) }.fire() }
        if (kind == SoundKind.CLICK || kind == SoundKind.TOGGLE || kind == SoundKind.SLIDER) buzz(ctx, kind)
    }

    /** Renders and prepares every sound on a background thread at app start. */
    @Synchronized
    fun warm() {
        for (k in SoundKind.values()) {
            runCatching { cache.getOrPut(k) { Voice(render(k)) }.prime() }
        }
    }

    private fun buzz(ctx: Context, kind: SoundKind) {
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                ctx.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val ms = if (kind == SoundKind.SLIDER) 5L else 8L
            v.vibrate(VibrationEffect.createOneShot(ms, 55))
        }
    }

    @Synchronized
    fun release() {
        for (v in cache.values) v.release()
        cache.clear()
    }
}
