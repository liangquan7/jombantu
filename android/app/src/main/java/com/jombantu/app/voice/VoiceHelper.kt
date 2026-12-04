package com.jombantu.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
        private const val TTS_CACHE_MAX_PHRASE_LEN = 60
        private const val TTS_CACHE_MAX_FILES = 25

        // Whisper/ASR silence hallucinations (normalized: lowercase, punctuation
        // and spaces stripped) that must never launch a guidance session.
        private val SILENCE_HALLUCINATIONS = setOf(
            "谢谢观看", "感谢观看", "谢谢收看", "感谢收看", "请不吝点赞", "欢迎订阅", "订阅频道",
            "字幕由", "字幕", "thankyou", "thanks", "thankyouforwatching", "thanksforwatching",
            "subtitles", "terimakasih", "terimakasihkeranamenonton", "you", "bye", "goodbye",
            "okay", "ok", "music", "applause"
        )

        // Pure greetings / fillers / interjections with no actionable task.
        private val FILLERS = setOf(
            "嗯", "啊", "哦", "呃", "喂", "哈", "哈哈", "你好", "您好", "嗨",
            "hello", "hi", "hey", "halo", "helo", "test", "testing", "测试"
        )

        @Volatile
        private var instance: VoiceHelper? = null

        fun get(context: Context): VoiceHelper =
            instance ?: synchronized(this) {
                instance ?: VoiceHelper(context.applicationContext).also { instance = it }
            }

        private fun normalizeForSilenceMatch(text: String): String =
            text.lowercase().filter { it.isLetterOrDigit() }

        /**
         * True when a transcript must NOT start a guidance session: blank, a
         * known ASR silence hallucination, a bare greeting/filler, or too short
         * to carry a real command. Valid short commands ("翻译", "pay TNB bill",
         * "帮我缴电费", "bayar bil") return false.
         */
        fun isLikelySilenceOrIncomplete(text: String): Boolean {
            val normalized = normalizeForSilenceMatch(text)
            if (normalized.isEmpty()) return true
            if (normalized in SILENCE_HALLUCINATIONS) return true
            if (normalized in FILLERS) return true
            val hasCjk = normalized.any { it.code in 0x4E00..0x9FFF }
            return if (hasCjk) normalized.length < 2 else normalized.length < 4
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

    /** Active temp speech_*.mp3 file so interruptions can delete it immediately. */
    private var currentTempAudioFile: File? = null

    private var androidTts: TextToSpeech? = null
    private val ttsReady = AtomicBoolean(false)
    private var pendingSpeakJob: (() -> Unit)? = null

    private var listener: SpeechListener? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        initAndroidTts()
    }

    fun setSpeechListener(newListener: SpeechListener?) {
        listener = newListener
    }

    /**
     * Compose state must ONLY be mutated on the Main thread: every listener
     * callback is therefore posted to the main handler.
     */
    private fun notifyListener(action: SpeechListener.() -> Unit) {
        mainHandler.post { listener?.action() }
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
        var result = tts.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (locale.language == "ms") {
                // Indonesian is mutually intelligible with Malay and commonly
                // available on devices where the ms-MY voice is not.
                result = tts.setLanguage(Locale("id", "ID"))
            }
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.ENGLISH)
            }
        }
        tts.setSpeechRate(0.85f)
    }

    fun prepareForLanguage(language: AppLanguage) {
        applyTtsLanguage()
    }

    /**
     * When the offline fallback speaks, try to honor the gender of the selected
     * ILMU voice (nova/shimmer are female, fable/onyx are male) by picking a
     * matching-locale Android TTS voice whose name hints at the right gender.
     * Falls back to the plain locale voice when nothing matches.
     *
     * When [requireOffline] is true (secrets like spelled-out passwords), only
     * voices verified `!isNetworkConnectionRequired` are eligible; English is
     * an acceptable fallback locale because spellOut() spells letters/symbols
     * as English words ("capital A, dash, dollar"). If no verified offline
     * voice exists at all, this FAILS CLOSED by returning false so the caller
     * never speaks a secret through a cloud-backed voice.
     *
     * @return whether a usable voice is set; false only in the fail-closed
     *         offline case (best-effort mode always returns true).
     */
    private fun applyPreferredAndroidTtsVoice(requireOffline: Boolean = false): Boolean {
        val tts = androidTts ?: return !requireOffline
        val result = runCatching {
            val preferFemale = IlmuApiClient.getSelectedVoice(context).isFemale
            val targetLocale = ttsLocaleFor(LanguageManager.language.value)
            val voices = tts.voices ?: return !requireOffline

            if (requireOffline) {
                val offlineVoices = voices.filter { !it.isNetworkConnectionRequired }
                if (offlineVoices.isEmpty()) return false
                // Prefer the UI locale; otherwise any offline English voice
                // (spellOut reads letters/symbols as English words).
                val offlineCandidates =
                    offlineVoices.filter { it.locale.language == targetLocale.language }
                        .ifEmpty { offlineVoices.filter { it.locale.language == Locale.ENGLISH.language } }
                        .ifEmpty { offlineVoices }
                val femaleHints = listOf("female", "woman", "f1", "f2", "zhi_female", "zh_female")
                val maleHints = listOf("male", "man", "m1", "m2", "zhi_male", "zh_male")
                val wanted = if (preferFemale) femaleHints else maleHints
                val pick = offlineCandidates.firstOrNull { v ->
                    val name = v.name.lowercase()
                    wanted.any { name.contains(it) }
                } ?: offlineCandidates.first()
                return tts.setVoice(pick) == TextToSpeech.SUCCESS
            }

            val localeMatch = voices.filter { it.locale.language == targetLocale.language }
            val candidates = localeMatch.ifEmpty { voices }
            val femaleHints = listOf("female", "woman", "f1", "f2", "zhi_female", "zh_female")
            val maleHints = listOf("male", "man", "m1", "m2", "zhi_male", "zh_male")
            val wanted = if (preferFemale) femaleHints else maleHints
            val pick = candidates.firstOrNull { v ->
                val name = v.name.lowercase()
                wanted.any { name.contains(it) }
            }
            if (pick != null) {
                if (tts.setVoice(pick) == TextToSpeech.SUCCESS) return true
            }
            // Clean fallback: restore the plain locale voice.
            applyTtsLanguage()
            true
        }
        return result.getOrDefault(!requireOffline)
    }

    fun isCurrentlyRecording(): Boolean = isRecording.get()

    /** Returns peak mic amplitude since last call (0..32767) for gentle end-of-speech detection. */
    fun currentMaxAmplitude(): Int =
        if (!isRecording.get()) 0 else runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)

    fun startRecording(): File? {
        // Assistant TTS must never bleed into the mic.
        stopSpeaking()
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
            if (recordingFile == file) {
                recordingFile?.delete()
                recordingFile = null
            }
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
            // Never clobber a NEWER recording started while transcription ran.
            if (recordingFile == file) recordingFile = null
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
            val cached = withContext(Dispatchers.IO) { cachedTtsFile(language, text) }
            val audio: ByteArray
            if (cached != null && cached.length() > 0) {
                audio = withContext(Dispatchers.IO) { cached.readBytes() }
            } else {
                audio = withContext(Dispatchers.IO) {
                    apiClient.synthesizeSpeech(text)
                }
                if (myGeneration != speakGeneration.get()) return
                if (text.length <= TTS_CACHE_MAX_PHRASE_LEN) {
                    storeTtsCache(language, text, audio)
                }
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
        speakWithAndroidTts(text, language, requireOffline = true)
    }

    private suspend fun playIlmuAudio(audio: ByteArray, fallbackText: String, language: AppLanguage) {
        val file = File.createTempFile("speech_", ".mp3", context.cacheDir)
        currentTempAudioFile = file
        val gen = speakGeneration.get()
        try {
            withContext(Dispatchers.IO) { file.writeBytes(audio) }
            if (gen != speakGeneration.get()) {
                file.delete()
                return
            }
            withContext(Dispatchers.Main) {
                if (gen != speakGeneration.get()) return@withContext
                val newPlayer = MediaPlayer()
                player = newPlayer
                newPlayer.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                newPlayer.setDataSource(file.absolutePath)
                newPlayer.setOnPreparedListener {
                    notifyListener { onSpeechStarted() }
                    it.start()
                }
                newPlayer.setOnCompletionListener {
                    it.release()
                    if (player === newPlayer) player = null
                    if (currentTempAudioFile === file) currentTempAudioFile = null
                    file.delete()
                    notifyListener { onSpeechFinished() }
                }
                newPlayer.setOnErrorListener { mp, _, _ ->
                    mp.release()
                    if (player === newPlayer) player = null
                    if (currentTempAudioFile === file) currentTempAudioFile = null
                    file.delete()
                    // Fail over to offline TTS WITHOUT reporting failure —
                    // the utterance still gets spoken, just via the fallback.
                    speakWithAndroidTts(fallbackText, language)
                    true
                }
                newPlayer.prepareAsync()
            }
        } catch (e: Exception) {
            runCatching { player?.release() }
            player = null
            if (currentTempAudioFile === file) currentTempAudioFile = null
            file.delete()
            speakWithAndroidTts(fallbackText, language)
        }
    }

    // ------------------------------------------------------------------
    // Disk TTS cache for short phrases
    // ------------------------------------------------------------------

    private fun ttsCacheDir(): File = File(context.cacheDir, "tts_cache").apply { mkdirs() }

    /** Currently selected ILMU voice, so a Settings voice switch busts the MP3 cache. */
    private fun selectedTtsVoiceId(): String =
        context.getSharedPreferences("jombantu_prefs", Context.MODE_PRIVATE)
            .getString("tts_voice_id", "nova") ?: "nova"

    /** SHA-256 of "<voiceId>:<language>:<text>" — cache key per phrase+voice+language. */
    private fun ttsCacheKey(language: AppLanguage, text: String): String {
        val voiceId = selectedTtsVoiceId()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$voiceId:${language.name}:$text".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun cachedTtsFile(language: AppLanguage, text: String): File? {
        if (text.length > TTS_CACHE_MAX_PHRASE_LEN) return null
        val file = File(ttsCacheDir(), ttsCacheKey(language, text) + ".mp3")
        return if (file.exists()) file else null
    }

    /** Stores an audio blob, evicting oldest files beyond [TTS_CACHE_MAX_FILES]. */
    private fun storeTtsCache(language: AppLanguage, text: String, audio: ByteArray) {
        scope.launch(Dispatchers.IO) {
            try {
                val file = File(ttsCacheDir(), ttsCacheKey(language, text) + ".mp3")
                file.writeBytes(audio)
                file.setLastModified(System.currentTimeMillis())
                val files = ttsCacheDir().listFiles { f -> f.isFile } ?: return@launch
                if (files.size > TTS_CACHE_MAX_FILES) {
                    files.sortedBy { it.lastModified() }
                        .take(files.size - TTS_CACHE_MAX_FILES)
                        .forEach { it.delete() }
                }
            } catch (e: Exception) {
                android.util.Log.w("JomBantuVoice", "TTS cache write failed", e)
            }
        }
    }

    private fun speakWithAndroidTts(text: String, language: AppLanguage, requireOffline: Boolean = false) {
        if (!ttsReady.get()) {
            pendingSpeakJob = { speakWithAndroidTts(text, language, requireOffline) }
            return
        }
        applyTtsLanguage()
        if (requireOffline) {
            if (!applyPreferredAndroidTtsVoice(requireOffline = true)) {
                // Fail closed: never route a spoken secret through a voice that
                // may require a network connection.
                notifyListener { onSpeechFailed() }
                mainHandler.post {
                    android.widget.Toast.makeText(
                        context,
                        "Offline voice pack required to read passwords aloud / 需要离线语音包才能朗读密码",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
                return
            }
        } else {
            applyPreferredAndroidTtsVoice(requireOffline = false)
        }
        val tts = androidTts ?: return
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                notifyListener { onSpeechStarted() }
            }

            override fun onDone(utteranceId: String?) {
                notifyListener { onSpeechFinished() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                notifyListener { onSpeechFailed() }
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
        currentTempAudioFile?.let { file ->
            currentTempAudioFile = null
            runCatching { file.delete() }
        }
        androidTts?.stop()
        // The UI's isSpeaking state must ALWAYS reset immediately on stop.
        notifyListener { onSpeechFinished() }
    }

    fun shutdown() {
        cancelRecording()
        stopSpeaking()
        scope.cancel()
        androidTts?.shutdown()
        androidTts = null
        ttsReady.set(false)
    }
}
