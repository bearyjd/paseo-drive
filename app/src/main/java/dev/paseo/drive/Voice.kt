package dev.paseo.drive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import android.media.AudioRecord
import android.media.AudioFormat
import android.media.MediaRecorder
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import java.io.File
import org.vosk.Model
import org.vosk.Recognizer
import org.json.JSONObject

/** Owned by the foreground service. All mutable state belongs to the main thread. */
class Voice(
    private val context: Context,
    private val recognized: (String) -> Unit,
    private val feedback: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)!!
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private var focus: AudioFocusRequest? = null
    private var mic: SpeechRecognizer? = null
    private var engine: TextToSpeech? = null
    private val worker = Executors.newSingleThreadExecutor()
    private var model: Model? = null // Worker thread only
    @Volatile private var capture: Any? = null
    private var ready = false
    private var pending: String? = null
    private var utterance: String? = null
    private var sequence = 0L
    private var remaining = 0
    private var closed = false
    private val deadline = Runnable { fail("Conversation ended.") }
    private val watchdog = Runnable { fail("Voice timed out.") }
    private val followUp = Runnable { beginListening() }

    private fun takeFocus(): Boolean {
        if (audio.mode != AudioManager.MODE_NORMAL) {
            fail("Audio is in use.")
            return false
        }
        if (focus != null) return true
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (focus === request && change < 0) fail("Voice interrupted.")
            }, main)
            .build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            fail("Audio focus unavailable.")
            return false
        }
        focus = request
        return true
    }

    private fun releaseFocus() {
        val request = focus ?: return
        focus = null
        audio.abandonAudioFocusRequest(request)
    }

    fun handsFree(enabled: Boolean) {
        silence()
        if (!enabled || closed) return
        remaining = 5
        main.postDelayed(deadline, 90_000)
        beginListening()
    }

    fun listen() {
        silence()
        beginListening()
    }

    private fun beginListening() {
        if (closed) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return fail("Allow microphone access while parked.")
        }
        try {
            if (!takeFocus()) return
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return offline()
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            mic = recognizer
            recognizer.setRecognitionListener(Listener(recognizer))
            main.postDelayed(watchdog, 20_000)
            recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (_: RuntimeException) {
            fail("Unable to start offline recognition.")
        }
    }

    private inner class Listener(private val source: SpeechRecognizer) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (mic === source) feedback("Listening…")
        }
        override fun onResults(results: Bundle?) {
            if (mic !== source) return
            main.removeCallbacks(watchdog)
            mic = null
            source.destroy()
            accept(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty())
        }
        override fun onError(error: Int) {
            if (mic !== source) return
            if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) {
                mic = null
                source.destroy()
                main.removeCallbacks(watchdog)
                return offline()
            }
            fail(when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                else -> "Recognition ended (error $error)."
            })
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun accept(text: String) {
        if (text.isBlank()) return fail("No speech detected.")
        if (text.trimEnd('.', '!').lowercase(Locale.US) in setOf("stop", "cancel", "stop listening"))
            return fail("Stopped.")
        if (remaining > 0) remaining--
        recognized(text)
        if (pending == null && utterance == null) silence()
    }

    // Model setup and all native decoder calls are serialized with destruction.
    private fun loadModel(): Model {
        model?.let { return it }
        val name = "vosk-model-small-en-us-0.15"
        val folder = File(context.noBackupFilesDir, name)
        val marker = File(folder, ".ready")
        if (!marker.exists()) {
            ZipInputStream(context.assets.open("$name.zip")).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val file = File(context.noBackupFilesDir, entry.name)
                    require(file.canonicalPath.startsWith(folder.canonicalPath + "/"))
                    file.parentFile!!.mkdirs()
                    file.outputStream().use { zip.copyTo(it) }
                }
            }
            marker.createNewFile()
        }
        return Model(folder.path).also { model = it }
    }

    private fun offline() {
        val token = Any()
        capture = token
        main.postDelayed(watchdog, 20_000)
        worker.execute {
            try {
                val text = Recognizer(loadModel(), 16000f).use { decoder ->
                    if (capture !== token) return@execute
                    val format = AudioFormat.Builder().setSampleRate(16000)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        throw SecurityException("Microphone unavailable")
                    val recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                        .setAudioFormat(format).setBufferSizeInBytes(32000).build()
                    try {
                        if (capture !== token) return@execute
                        recorder.startRecording()
                        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                        main.post { if (capture === token) feedback("Listening…") }
                        val samples = ShortArray(1600)
                        var result = ""
                        while (capture === token && result.isBlank()) {
                            val count = recorder.read(samples, 0, samples.size)
                            check(count > 0)
                            if (decoder.acceptWaveForm(samples, count)) {
                                result = JSONObject(decoder.result).optString("text").trim()
                            }
                        }
                        result
                    } finally {
                        recorder.release()
                    }
                }
                main.post {
                    if (capture === token) {
                        capture = null
                        main.removeCallbacks(watchdog)
                        accept(text)
                    }
                }
            } catch (_: Exception) {
                main.post { if (capture === token) fail("Offline recognition unavailable.") }
            } catch (_: LinkageError) {
                main.post { if (capture === token) fail("Unsupported offline speech library.") }
            }
        }
    }

    fun prompt(text: String) {
        silence()
        if (closed || text.isBlank()) return
        remaining = 1
        main.postDelayed(deadline, 60_000)
        speak(text)
    }

    fun announce(text: String) {
        if (focus == null && pending == null && remaining == 0) speak(text)
    }

    fun speak(text: String) {
        if (closed || text.isBlank()) return
        if (capture != null || mic != null || utterance != null || pending != null) silence()
        main.removeCallbacks(followUp)
        pending = text.take(500)
        main.postDelayed(watchdog, 40_000)
        if (ready) return play()
        if (engine == null) {
            try {
                engine = TextToSpeech(context) { status -> main.post { initialize(status) } }
            } catch (_: RuntimeException) {
                fail("Speech engine unavailable.")
            }
        }
    }

    private fun initialize(status: Int) {
        val tts = engine ?: return
        val voice = if (status == TextToSpeech.SUCCESS) tts.voices.orEmpty()
            .filter { it.locale.language == "en" && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .maxByOrNull { if (it.locale == Locale.US) 1 else 0 } else null
        if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS ||
            tts.setAudioAttributes(attributes) != TextToSpeech.SUCCESS) {
            tts.shutdown()
            engine = null
            if (pending != null) fail("Install an offline English speech voice while parked.")
            return
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { main.post { finished(id, true) } }
            @Deprecated("Required by UtteranceProgressListener")
            override fun onError(id: String?) { main.post { finished(id, false) } }
            override fun onStop(id: String?, interrupted: Boolean) { main.post { finished(id, false) } }
        })
        ready = true
        play()
    }

    private fun play() {
        val text = pending ?: return
        if (!takeFocus()) return
        pending = null
        utterance = (++sequence).toString()
        if (engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utterance) != TextToSpeech.SUCCESS) {
            fail("Unable to play speech.")
        }
    }

    private fun finished(id: String?, success: Boolean) {
        if (id == null || utterance != id) return
        utterance = null
        main.removeCallbacks(watchdog)
        if (!success) return fail("Speech interrupted.")
        if (remaining > 0) main.postDelayed(followUp, 450)
        else {
            main.removeCallbacks(deadline)
            releaseFocus()
        }
    }

    private fun fail(message: String) {
        silence()
        feedback(message)
    }

    fun silence() {
        remaining = 0
        main.removeCallbacks(deadline)
        main.removeCallbacks(watchdog)
        main.removeCallbacks(followUp)
        capture = null
        val old = mic
        mic = null
        old?.cancel()
        old?.destroy()
        pending = null
        utterance = null
        if (ready) engine?.stop()
        releaseFocus()
    }

    fun close() {
        if (closed) return
        closed = true
        worker.execute { model?.close() }
        worker.shutdown()
        silence()
        ready = false
        engine?.shutdown()
        engine = null
    }
}
