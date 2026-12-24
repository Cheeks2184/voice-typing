package com.voicetyping.readaloud

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.voicetyping.audio.WavFile
import com.voicetyping.net.OpenRouterClient
import com.voicetyping.net.OpenRouterClient.Problem
import com.voicetyping.net.OpenRouterClient.SpeechResult
import com.voicetyping.settings.Prefs
import com.voicetyping.settings.SecretStore
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.Semaphore

/**
 * Speaks text with the voice model chosen in settings, through OpenRouter.
 *
 * Pipeline: the text is cleaned and split into pieces ([SpeechText]); a background thread
 * voices the pieces in order into small audio files, staying at most [AHEAD] pieces ahead
 * of playback; the main thread plays them back to back with MediaPlayer, chaining the
 * next player so there's no gap between pieces. Speech therefore starts as soon as the
 * short first piece is ready, however long the message is.
 *
 * Audio focus: takes transient focus (music pauses, then resumes afterwards) and pauses
 * itself if something else takes focus, such as a call.
 *
 * Main-thread API. Each [play] starts a new session; anything from an older session
 * (late downloads, callbacks) is ignored by [session] checks.
 */
class ReadAloudPlayer(private val context: Context, private val listener: Listener) {

    enum class Phase {
        /** Waiting for audio: before the first piece, or if playback caught up with downloads. */
        PREPARING,
        PLAYING,
        PAUSED,
    }

    interface Listener {
        fun onPhase(phase: Phase)
        /** Everything was read. */
        fun onFinished()
        /** Reading stopped because a piece couldn't be voiced. */
        fun onFailed(problem: Problem)
    }

    private data class Piece(val file: File?, val problem: Problem?)

    private val prefs = Prefs(context)
    private val secrets = SecretStore(context)
    private val client = OpenRouterClient()
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val dir = File(context.cacheDir, "read-aloud")
    /**
     * One thread per session (pooled). A stopped session's request can't be interrupted
     * mid-download, so a new session mustn't queue behind it; its late result is simply
     * discarded by the [session] check.
     */
    private val fetcher = Executors.newCachedThreadPool { Thread(it, "read-aloud") }

    private var session = 0
    private var fetchJob: Future<*>? = null
    /** Pieces voiced but not yet played; limits how far ahead (and how much it costs) we fetch. */
    private var aheadPermits = Semaphore(AHEAD)

    private val pieces = mutableMapOf<Int, Piece>()
    private var pieceCount = 0
    private var playingIndex = -1
    private var current: MediaPlayer? = null
    private var next: MediaPlayer? = null
    private var nextIndex = -1
    private var phase: Phase? = null
    /** Paused because a call or other audio took over for a while; resumes when it ends. */
    private var pausedByFocus = false
    /** Audio focus wasn't granted (for example during a call): wait paused instead of talking over it. */
    private var focusDenied = false

    val isActive: Boolean get() = phase != null

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (phase == Phase.PLAYING || phase == Phase.PREPARING) {
                    // Also while still preparing, so the first piece doesn't start over a call.
                    pausedByFocus = change != AudioManager.AUDIOFOCUS_LOSS
                    if (phase == Phase.PLAYING) current?.pause()
                    setPhase(Phase.PAUSED)
                }
                AudioManager.AUDIOFOCUS_GAIN -> if (pausedByFocus) {
                    pausedByFocus = false
                    resume()
                }
            }
        }, main)
        .build()

    // ------------------------------------------------------------------ control

    /** Starts reading [rawText] from the beginning, replacing anything already playing. */
    fun play(rawText: String) {
        stop()
        val text = SpeechText.clean(rawText)
        val parts = SpeechText.chunks(text, modelLimit = prefs.voiceMaxChars)
        if (parts.isEmpty()) {
            listener.onFinished()
            return
        }
        val apiKey = secrets.getApiKey()
        if (apiKey == null) {
            listener.onFailed(Problem.KEY_REJECTED)
            return
        }
        val gen = ++session
        pieceCount = parts.size
        playingIndex = 0
        setPhase(Phase.PREPARING)
        focusDenied = !requestFocus()

        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val permits = Semaphore(AHEAD).also { aheadPermits = it }
        val model = prefs.voiceModel
        val voice = prefs.voice
        val speed = prefs.effectiveVoiceSpeed
        var format = OpenRouterClient.pickFormat(prefs.voiceFormats)
        Log.i(TAG, "Reading ${text.length} chars in ${parts.size} pieces with $model ($format)")

        fetchJob = fetcher.submit {
            try {
                for ((i, part) in parts.withIndex()) {
                    permits.acquire()
                    var piece = voicePiece(apiKey, model, voice, speed, part, format, gen, i)
                    // A typed-in model we know nothing about may not do MP3: retry once as raw PCM.
                    if (i == 0 && piece.problem == Problem.AUDIO_REJECTED && format == "mp3") {
                        format = "pcm"
                        piece = voicePiece(apiKey, model, voice, speed, part, format, gen, i)
                    }
                    main.post { onPieceReady(gen, i, piece) }
                    if (piece.problem != null) break
                }
            } catch (_: InterruptedException) {
                // stop() or a new play(): this session is over.
            } catch (e: Exception) {
                // Anything else (a full disk, say) mustn't leave the bar spinning forever.
                Log.w(TAG, "Couldn't prepare the audio", e)
                main.post { if (gen == session) fail(Problem.UNKNOWN) }
            }
        }
    }

    fun pause() {
        if (phase != Phase.PLAYING) return
        current?.pause()
        setPhase(Phase.PAUSED)
    }

    fun resume() {
        if (phase != Phase.PAUSED) return
        pausedByFocus = false
        // Still not allowed to play (a call is going on): stay paused.
        focusDenied = !requestFocus()
        if (focusDenied) return
        val player = current
        if (player != null) {
            player.start()
            setPhase(Phase.PLAYING)
        } else {
            // Paused while still waiting for audio: carry on waiting.
            setPhase(Phase.PREPARING)
            startPieceIfReady()
        }
    }

    /** Stops and forgets everything; safe to call at any time. */
    fun stop() {
        session++
        fetchJob?.cancel(true)
        fetchJob = null
        releasePlayers()
        pieces.clear()
        pieceCount = 0
        playingIndex = -1
        pausedByFocus = false
        focusDenied = false
        if (phase != null) audio.abandonAudioFocusRequest(focusRequest)
        phase = null
        dir.listFiles()?.forEach { it.delete() }
    }

    /** For the service's shutdown: stops and frees the background thread. */
    fun release() {
        stop()
        fetcher.shutdownNow()
    }

    // ------------------------------------------------------------------ fetching (background)

    private fun voicePiece(
        apiKey: String, model: String, voice: String?, speed: Double?,
        text: String, format: String, gen: Int, index: Int,
    ): Piece {
        val raw = File(dir, "s$gen-$index.$format")
        val result = client.synthesize(apiKey, model, voice, speed, text, format, raw)
        if (result is SpeechResult.Failure) {
            Log.w(TAG, "Piece $index failed: ${result.problem} ${result.detail}")
            raw.delete()
            return Piece(null, result.problem)
        }
        if (format != "pcm") return Piece(raw, null)
        // Raw PCM has no header; MediaPlayer needs one.
        val wav = File(dir, "s$gen-$index.wav")
        WavFile.wrapRawPcm(raw, wav, OpenRouterClient.pcmSampleRate(model))
        raw.delete()
        return Piece(wav, null)
    }

    // ------------------------------------------------------------------ playback (main thread)

    private fun onPieceReady(gen: Int, index: Int, piece: Piece) {
        if (gen != session) {
            piece.file?.delete()
            return
        }
        pieces[index] = piece
        if (current == null) startPieceIfReady() else prepareNext()
    }

    /** Starts [playingIndex] if it's downloaded (used at the start and after catching up). */
    private fun startPieceIfReady() {
        if (phase == Phase.PAUSED) return
        val piece = pieces[playingIndex] ?: run { setPhase(Phase.PREPARING); return }
        if (piece.problem != null) {
            fail(piece.problem)
            return
        }
        if (focusDenied) {
            // Ready, but something else has the audio: wait for Play.
            setPhase(Phase.PAUSED)
            return
        }
        val player = newPlayer(piece.file!!) ?: run { fail(Problem.UNKNOWN); return }
        current = player
        player.start()
        setPhase(Phase.PLAYING)
        prepareNext()
    }

    /** Chains the following piece onto the current one, once it's downloaded. */
    private fun prepareNext() {
        val player = current ?: return
        val following = playingIndex + 1
        if (next != null || following >= pieceCount) return
        val piece = pieces[following] ?: return
        if (piece.problem != null) return // reported when playback reaches it
        // A bad look-ahead piece mustn't cut off the one playing: report it when it's reached.
        val prepared = newPlayer(piece.file!!) ?: run { markBroken(following); return }
        next = prepared
        nextIndex = following
        player.setNextMediaPlayer(prepared)
    }

    private fun onPieceFinished(finished: MediaPlayer) {
        if (finished !== current) return
        val done = playingIndex
        pieces.remove(done)?.file?.delete()
        aheadPermits.release()
        finished.release()
        playingIndex = done + 1

        if (playingIndex >= pieceCount) {
            current = null
            val l = listener
            stop()
            l.onFinished()
            return
        }
        val chained = next
        if (chained != null && nextIndex == playingIndex) {
            // Normally Android has already started it seamlessly. If it was chained a moment
            // too late (after this piece ended), or a pause landed on the finished player
            // during the handoff, bring it in line with what the person sees.
            current = chained
            next = null
            if (phase == Phase.PAUSED) {
                if (chained.isPlaying) chained.pause()
            } else if (!chained.isPlaying) {
                chained.start()
            }
            prepareNext()
        } else {
            current = null
            startPieceIfReady()
        }
    }

    /** A ready-to-start player for [file], or null if it can't be played (the caller decides what that means). */
    private fun newPlayer(file: File): MediaPlayer? {
        val player = MediaPlayer()
        return try {
            player.apply {
                setAudioAttributes(attributes)
                setDataSource(file.absolutePath)
                setOnCompletionListener { onPieceFinished(it) }
                setOnErrorListener { mp, what, extra ->
                    Log.w(TAG, "Playback error $what/$extra")
                    when {
                        mp === current -> fail(Problem.UNKNOWN)
                        mp === next -> {
                            // The look-ahead broke: unchain it so the current piece plays out.
                            current?.setNextMediaPlayer(null)
                            markBroken(nextIndex)
                        }
                    }
                    true
                }
                prepare() // local file: quick
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't play a piece", e)
            player.release()
            null
        }
    }

    /** Piece [index] can't be played: drop its player and file, and fail when playback gets there. */
    private fun markBroken(index: Int) {
        if (nextIndex == index) {
            next?.release()
            next = null
            nextIndex = -1
        }
        pieces[index]?.file?.delete()
        pieces[index] = Piece(null, Problem.UNKNOWN)
    }

    private fun requestFocus(): Boolean =
        audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    private fun fail(problem: Problem) {
        stop()
        listener.onFailed(problem)
    }

    private fun releasePlayers() {
        current?.release()
        next?.release()
        current = null
        next = null
        nextIndex = -1
    }

    private fun setPhase(p: Phase) {
        if (phase == p) return
        phase = p
        listener.onPhase(p)
    }

    private companion object {
        const val TAG = "VoiceTypingReadAloud"
        /** Pieces voiced ahead of playback. Two keeps it seamless without paying for much unheard audio if stopped. */
        const val AHEAD = 2
    }
}
