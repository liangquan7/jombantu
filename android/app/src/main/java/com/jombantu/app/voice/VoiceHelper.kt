package com.jombantu.app.voice

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.ui.i18n.LanguageManager

/**
 * Records voice to a cache .m4a (MediaRecorder AAC) and transcribes it via ilmu-asr-v4.2.
 * Speaks text via ilmu-tts-v2.1, with instant fallback to the offline Android TextToSpeech
 * (rate 0.85f) whenever the network TTS fails or we appear to be offline.
 */
class VoiceHelper private constructor(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val BIT_RATE = 96_000

        @Volatile
        private var instance: VoiceHelper? = null

        fun get(context: Context): VoiceHelper =
            instance ?: synchronized(this) {
                instance ?: VoiceHelper(context.applicationContext).also { instance = it }
            }
    }

    interface SpeechListener {
        fun onSpeechStarted()
        fun onSpeechFinished()
        fun onSpeechFailed()
    }

    private val apiClient: IlmuApiClient = IlmuApiClient.get(context)

    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var isRecording = AtomicBoolean(false)
    private val speakGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    private var player: MediaPlayer? = null

    private var androidTts: TextToSpeech? = null
    private val ttsReady = AtomicBoolean(false)
    private var pendingSpeakJob: (() -> Unit)? = null

    private var listener: SpeechListener? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    init {
        initAndroidTts()
    }

    fun setSpeechListener(newListener: SpeechListener?) {
        listener = newListener
    }

    private fun initAndroidTts() {
        androidTts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady.set(true)
                applyTtsLanguage()
                pendingSpeakJob?.let { job ->
                    pendingSpeakJob = null
                    mainHandler.post(job)
                }
            }
        }
    }

    private fun ttsLocaleFor(language: AppLanguage): Locale = when (language) {
        AppLanguage.ZH -> Locale.SIMPLIFIED_CHINESE
        AppLanguage.BM -> Locale("ms", "MY")
        AppLanguage.EN -> Locale.ENGLISH
    }

    private fun applyTtsLanguage() {
        val tts = androidTts ?: return
        val locale = ttsLocaleFor(LanguageManager.language.value)
        val result = tts.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.ENGLISH)
        }
        tts.setSpeechRate(0.85f)
    }

    fun prepareForLanguage(language: AppLanguage) {
        applyTtsLanguage()
    }

    fun isCurrentlyRecording(): Boolean = isRecording.get()

    /** Returns peak mic amplitude since last call (0..32767) for gentle end-of-speech detection. */
    fun currentMaxAmplitude(): Int =
        if (!isRecording.get()) 0 else runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)

    fun startRecording(): File? {
        if (isRecording.get()) return recordingFile
        val dir = File(context.cacheDir, "voice").apply { mkdirs() }
        val file = File(dir, "recording_${System.currentTimeMillis()}.m4a")
        return try {
            val newRecorder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            newRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            newRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            newRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            newRecorder.setAudioSamplingRate(SAMPLE_RATE)
            newRecorder.setAudioEncodingBitRate(BIT_RATE)
            newRecorder.setAudioChannels(1)
            newRecorder.setOutputFile(file.absolutePath)
            newRecorder.prepare()
            newRecorder.start()
            recorder = newRecorder
            recordingFile = file
            isRecording.set(true)
            file
        } catch (e: Exception) {
            android.util.Log.e("JomBantuVoice", "startRecording failed", e)
            runCatching { recorder?.release() }
            recorder = null
            file.delete()
            isRecording.set(false)
            null
        }
    }

    /** Stops the recording and transcribes it with ilmu-asr-v4.2. Returns spoken text or null. */
    suspend fun stopRecordingAndTranscribe(): String? {
        if (!isRecording.get()) return null
        val file = recordingFile
        isRecording.set(false)
        try {
            recorder?.stop()
        } catch (e: Exception) {
            // Recording too short — treat as empty.
        }
        recorder?.release()
        recorder = null
        if (file == null || !file.exists() || file.length() < 512) {
            recordingFile?.delete()
            recordingFile = null
            return null
        }
        return try {
            withContext(Dispatchers.IO) {
                val text = apiClient.transcribeAudio(file).trim()
                if (text.isEmpty()) null else text
            }
        } catch (e: Exception) {
            android.util.Log.e("JomBantuVoice", "transcribeAudio failed", e)
            null
        } finally {
            file.delete()
            recordingFile = null
        }
    }

    fun cancelRecording() {
        if (!isRecording.get()) return
        isRecording.set(false)
        try {
            recorder?.stop()
        } catch (e: Exception) {
        }
        recorder?.release()
        recorder = null
        recordingFile?.delete()
        recordingFile = null
    }

    /** Speaks via ILMU TTS; on any failure falls back instantly to Android offline TTS. */
    suspend fun speak(text: String, language: AppLanguage) {
        if (text.isBlank()) return
        stopSpeaking()
        val myGeneration = speakGeneration.incrementAndGet()
        try {
            val audio = withContext(Dispatchers.IO) {
                apiClient.synthesizeSpeech(text)
            }
            if (myGeneration != speakGeneration.get()) return
            playIlmuAudio(audio, text, language)
        } catch (e: Exception) {
            if (myGeneration != speakGeneration.get()) return
            speakWithAndroidTts(text, language)
        }
    }

    /**
     * Speaks via the offline Android TTS only — zero network/ILMU API calls,
     * used for secrets like spelled-out vault passwords.
     */
    fun speakLocalOnly(text: String, language: AppLanguage) {
        if (text.isBlank()) return
        stopSpeaking()
        speakWithAndroidTts(text, language)
    }

    private fun playIlmuAudio(audio: ByteArray, fallbackText: String, language: AppLanguage) {
        val dir = File(context.cacheDir, "tts").apply { mkdirs() }
        val file = File(dir, "speech_${System.currentTimeMillis()}.mp3")
        try {
            file.writeBytes(audio)
            val newPlayer = MediaPlayer()
            player = newPlayer
            newPlayer.setDataSource(file.absolutePath)
            newPlayer.setOnPreparedListener {
                listener?.onSpeechStarted()
                it.start()
            }
            newPlayer.setOnCompletionListener {
                it.release()
                if (player === newPlayer) player = null
                file.delete()
                listener?.onSpeechFinished()
            }
            newPlayer.setOnErrorListener { mp, _, _ ->
                mp.release()
                if (player === newPlayer) player = null
                file.delete()
                speakWithAndroidTts(fallbackText, language)
                listener?.onSpeechFailed()
                true
            }
            newPlayer.prepare()
        } catch (e: Exception) {
            runCatching { player?.release() }
            player = null
            file.delete()
            speakWithAndroidTts(fallbackText, language)
        }
    }

    private fun speakWithAndroidTts(text: String, language: AppLanguage) {
        if (!ttsReady.get()) {
            pendingSpeakJob = { speakWithAndroidTts(text, language) }
            return
        }
        applyTtsLanguage()
        val tts = androidTts ?: return
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                listener?.onSpeechStarted()
            }

            override fun onDone(utteranceId: String?) {
                listener?.onSpeechFinished()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                listener?.onSpeechFailed()
            }
        })
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jombantu_${System.currentTimeMillis()}")
    }

    fun stopSpeaking() {
        speakGeneration.incrementAndGet()
        try {
            player?.let { p ->
                if (p.isPlaying) p.stop()
                p.release()
            }
        } catch (e: Exception) {
        }
        player = null
        androidTts?.stop()
    }

    fun shutdown() {
        cancelRecording()
        stopSpeaking()
        androidTts?.shutdown()
        androidTts = null
        ttsReady.set(false)
    }
}
