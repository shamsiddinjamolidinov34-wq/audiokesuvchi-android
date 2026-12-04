package uz.accessibility.audiocutter

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tvStatus: TextView
    private lateinit var btnStep: Button

    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var pcmData: ByteArray? = null
    private var sampleRate = 44100
    private var channels = 2
    private var durationMs: Long = 0L

    private var cursorMs: Long = 0L
    private var startMs: Long = 0L
    private var endMs: Long = 0L

    private val stepsMs = longArrayOf(1L, 10L, 100L, 1000L, 5000L)
    private var stepIndex = 2 // 100 ms

    @Volatile
    private var audioTrack: AudioTrack? = null
    @Volatile
    private var isPlaying = false

    private val openAudioLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                loadAudioFile(uri)
            } else {
                announce("Fayl tanlash bekor qilindi.")
            }
        }

    private val saveAudioLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri: Uri? ->
            if (uri != null) {
                exportTrimmedWav(uri)
            } else {
                announce("Saqlash bekor qilindi.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnStep = findViewById(R.id.btnStep)
        tts = TextToSpeech(this, this)

        findViewById<Button>(R.id.btnOpen).setOnClickListener {
            openAudioLauncher.launch(arrayOf("audio/*"))
        }

        btnStep.setOnClickListener {
            stepIndex = (stepIndex + 1) % stepsMs.size
            val step = stepsMs[stepIndex]
            btnStep.text = "Qadam: ${step} ms (O'zgartirish)"
            btnStep.contentDescription = "Harakatlanish qadami ${step} millisekund"
            announce("Qadam kattaligi ${step} millisekund")
        }

        findViewById<Button>(R.id.btnBack).setOnClickListener {
            moveCursor(-stepsMs[stepIndex])
        }

        findViewById<Button>(R.id.btnForward).setOnClickListener {
            moveCursor(stepsMs[stepIndex])
        }

        findViewById<Button>(R.id.btnPlayCursor).setOnClickListener {
            if (pcmData == null) {
                announce("Avval audio fayl oching.")
            } else {
                val previewEnd = minOf(durationMs, cursorMs + 5000L)
                playRange(cursorMs, previewEnd)
            }
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopPlayback()
            announce("To'xtatildi.")
        }

        findViewById<Button>(R.id.btnSetStart).setOnClickListener {
            if (pcmData == null) {
                announce("Avval audio fayl oching.")
                return@setOnClickListener
            }
            if (cursorMs >= endMs) {
                announce("Boshlanish nuqtasi tugash nuqtasidan oldin bo'lishi kerak.")
                return@setOnClickListener
            }
            startMs = cursorMs
            announce("Boshlanish nuqtasi: ${formatMs(startMs)}")
        }

        findViewById<Button>(R.id.btnSetEnd).setOnClickListener {
            if (pcmData == null) {
                announce("Avval audio fayl oching.")
                return@setOnClickListener
            }
            if (cursorMs <= startMs) {
                announce("Tugash nuqtasi boshlanish nuqtasidan keyin bo'lishi kerak.")
                return@setOnClickListener
            }
            endMs = cursorMs
            announce("Tugash nuqtasi: ${formatMs(endMs)}")
        }

        findViewById<Button>(R.id.btnPreview).setOnClickListener {
            if (pcmData == null) {
                announce("Avval audio fayl oching.")
            } else {
                announce("Kesiladigan qism ijro etilmoqda.")
                playRange(startMs, endMs)
            }
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            if (pcmData == null) {
                announce("Avval audio fayl oching.")
                return@setOnClickListener
            }
            if (endMs <= startMs) {
                announce("Kesish oralig'i noto'g'ri.")
                return@setOnClickListener
            }
            saveAudioLauncher.launch("kesilgan_audio.wav")
        }

        findViewById<Button>(R.id.btnInfo).setOnClickListener {
            if (pcmData == null) {
                announce("Fayl ochilmagan.")
            } else {
                announce(
                    "Joriy vaqt: ${formatMs(cursorMs)}. " +
                        "Boshlanish: ${formatMs(startMs)}. " +
                        "Tugash: ${formatMs(endMs)}. " +
                        "Qadam: ${stepsMs[stepIndex]} millisekund."
                )
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val uzLocale = Locale("uz", "UZ")
            val res = tts?.setLanguage(uzLocale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.getDefault()
            }
            ttsReady = true
            announce("Dastur tayyor. Audio fayl ochish tugmasini bosing.")
        }
    }

    private fun announce(message: String) {
        runOnUiThread {
            tvStatus.text = message
            tvStatus.announceForAccessibility(message)
            if (ttsReady) {
                tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "status_utterance")
            }
        }
    }

    private fun moveCursor(deltaMs: Long) {
        if (pcmData == null) {
            announce("Avval audio fayl oching.")
            return
        }
        cursorMs = (cursorMs + deltaMs).coerceIn(0L, durationMs)
        announce("Vaqt: ${formatMs(cursorMs)}")
    }

    private fun formatMs(ms: Long): String {
        val minutes = ms / 60000L
        val seconds = (ms % 60000L) / 1000L
        val millis = ms % 1000L
        val sb = StringBuilder()
        if (minutes > 0) sb.append("$minutes daqiqa ")
        if (seconds > 0 || minutes > 0) sb.append("$seconds sekund ")
        sb.append("$millis millisekund")
        return sb.toString()
    }

    private fun msToByteOffset(ms: Long): Int {
        val frameSize = channels * 2
        val rawByte = ((ms * sampleRate * frameSize) / 1000L).toInt()
        val aligned = rawByte - (rawByte % frameSize)
        val maxLen = pcmData?.size ?: 0
        return aligned.coerceIn(0, maxLen)
    }

    private fun loadAudioFile(uri: Uri) {
        stopPlayback()
        announce("Audio fayl yuklanmoqda, kuting...")
        thread {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(this, uri, null)
                var audioTrackIndex = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        format = f
                        break
                    }
                }
                if (audioTrackIndex < 0 || format == null) {
                    announce("Audio trek topilmadi.")
                    return@thread
                }
                extractor.selectTrack(audioTrackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

                val codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val out = ByteArrayOutputStream()
                val info = MediaCodec.BufferInfo()
                var sawInputEOS = false
                var sawOutputEOS = false

                while (!sawOutputEOS) {
                    if (!sawInputEOS) {
                        val inIdx = codec.dequeueInputBuffer(10000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(buf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                sawInputEOS = true
                            } else {
                                codec.queueInputBuffer(
                                    inIdx, 0, sampleSize, extractor.sampleTime, 0
                                )
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10000)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if (info.size > 0) {
                            val chunk = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.get(chunk)
                            out.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEOS = true
                        }
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }

                codec.stop()
                codec.release()

                val decoded = out.toByteArray()
                pcmData = decoded
                val frameSize = channels * 2
                val totalFrames = decoded.size / frameSize
                durationMs = (totalFrames * 1000L) / sampleRate
                cursorMs = 0L
                startMs = 0L
                endMs = durationMs

                announce(
                    "Fayl yuklandi. Umumiy uzunligi: ${formatMs(durationMs)}. " +
                        "Hozirgi qadam ${stepsMs[stepIndex]} millisekund."
                )
            } catch (e: Exception) {
                announce("Faylni ochishda xatolik: ${e.message}")
            } finally {
                extractor.release()
            }
        }
    }

    private fun playRange(fromMs: Long, toMs: Long) {
        val data = pcmData ?: return
        stopPlayback()
        val startByte = msToByteOffset(fromMs)
        val endByte = msToByteOffset(toMs)
        if (endByte <= startByte) return

        val channelConfig =
            if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT
        )

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelConfig)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack = track
        isPlaying = true
        track.play()

        thread {
            try {
                var offset = startByte
                val chunkSize = 4096
                while (isPlaying && offset < endByte) {
                    val toWrite = minOf(chunkSize, endByte - offset)
                    val written = track.write(data, offset, toWrite)
                    if (written <= 0) break
                    offset += written
                }
            } finally {
                isPlaying = false
                try {
                    track.stop()
                    track.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun stopPlayback() {
        isPlaying = false
        try {
            audioTrack?.pause()
            audioTrack?.flush()
        } catch (_: Exception) {
        }
    }

    private fun exportTrimmedWav(uri: Uri) {
        val data = pcmData ?: return
        announce("Kesilmoqda va saqlanmoqda...")
        thread {
            try {
                val startByte = msToByteOffset(startMs)
                val endByte = msToByteOffset(endMs)
                val pcmLength = endByte - startByte
                contentResolver.openOutputStream(uri)?.use { out ->
                    writeWavHeader(out, pcmLength, sampleRate, channels, 16)
                    out.write(data, startByte, pcmLength)
                }
                announce(
                    "Muvaffaqiyatli saqlandi. Kesilgan qism: ${formatMs(endMs - startMs)}"
                )
            } catch (e: Exception) {
                announce("Saqlashda xatolik: ${e.message}")
            }
        }
    }

    private fun writeWavHeader(
        out: OutputStream,
        pcmLength: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ) {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + pcmLength)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign)
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray())
        header.putInt(pcmLength)
        out.write(header.array())
    }

    override fun onDestroy() {
        stopPlayback()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
