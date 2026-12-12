package ai.venice.goldeneyes

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * A short wooden click, synthesised once at 44.1 kHz and held in memory, so no
 * audio asset has to ship and nothing is licensed. Fails silently.
 */
object Sounds {
    private const val RATE = 44_100
    private const val MS = 26

    private var samples: ShortArray? = null
    private var track: AudioTrack? = null

    private fun build(): ShortArray {
        samples?.let { return it }
        val n = RATE * MS / 1000
        val out = ShortArray(n)
        val rnd = Random(7)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val body = sin(2 * PI * 2150.0 * t) * exp(-t * 95.0) * 0.55
            val tick = (rnd.nextDouble() * 2 - 1) * exp(-t * 420.0) * 0.30
            val fade = if (i > n - 240) (n - i) / 240.0 else 1.0
            out[i] = ((body + tick) * fade * Short.MAX_VALUE * 0.55).toInt().toShort()
        }
        samples = out
        return out
    }

    fun click(ctx: Context) {
        play()
        buzz(ctx)
    }

    private fun play() {
        runCatching {
            val data = build()
            val t = track ?: AudioTrack.Builder()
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
                .also {
                    it.write(data, 0, data.size)
                    track = it
                }
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.reloadStaticData()
            t.play()
        }.onFailure {
            runCatching { track?.release() }
            track = null
        }
    }

    private fun buzz(ctx: Context) {
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(VibratorManager::class.java)).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            v.vibrate(VibrationEffect.createOneShot(8, 60))
        }
    }

    fun release() {
        runCatching { track?.release() }
        track = null
    }
}
