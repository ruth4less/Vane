package app.aether

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import app.aether.core.model.PlaybackState
import app.aether.core.model.PlaybackStatus
import app.aether.player.PlaybackConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The playing song as the listener's Discord status, while they've switched it on. Vane only hands the
 * song to the separate "Vane for Discord" app on this phone, which holds Discord's own (closed) kit:
 * nothing of Discord's is in Vane, and no account or password is asked for. Paused, it's taken down.
 */
class DiscordPresence(
    private val app: Context,
    private val scope: CoroutineScope,
    private val playback: PlaybackConnection,
    private val on: StateFlow<Boolean>,
) {
    private var companion: Messenger? = null
    private var bound = false
    private var song: Bundle? = null
    private var boundAt = 0L
    private var sentAt = 0L

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            companion = Messenger(service)
            song?.let { send(SHOW, it) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            companion = null
        }

        override fun onBindingDied(name: ComponentName) = drop()
    }

    fun start() {
        scope.launch(Dispatchers.Main) {
            combine(playback.state, on, ::Pair).collectLatest { (state, on) ->
                when {
                    !on -> drop()
                    // The queue's end leaves the player still "wanting" to play: nothing is, so it comes down.
                    state.status == PlaybackStatus.ENDED || state.status == PlaybackStatus.ERROR -> drop()
                    // Looked at again every few seconds, for a seek: the status counts from where the song began.
                    state.isPlaying -> while (true) {
                        show(state)
                        delay(3_000)
                    }
                    // Between songs it's still wanted, and what's up stays up.
                    !state.wanted -> {
                        delay(1_500)
                        drop()
                    }
                }
            }
        }
    }

    private fun show(state: PlaybackState) {
        // A connection that never came, or was lost and not given back, is made again.
        if (bound && companion == null && SystemClock.elapsedRealtime() - boundAt > 6_000) drop()
        val track = state.current ?: return
        val start = System.currentTimeMillis() - playback.positionNow()
        val id = track.id.toString()
        val last = song
        val same = last != null && last.getString("id") == id && abs(last.getLong("start") - start) < 3_000
        // Said again now and then, so a message the other side missed doesn't leave an old song up.
        if (same && SystemClock.elapsedRealtime() - sentAt < 30_000) return
        val next = Bundle().apply {
            putString("id", id)
            putString("title", track.title)
            putString("artist", track.artistLine)
            putString("art", track.artwork.url(512))
            putLong("start", start)
            putLong("end", if (state.durationMs > 0) start + state.durationMs else 0L)
        }
        song = next
        sentAt = SystemClock.elapsedRealtime()
        if (!bound) {
            val intent = Intent("app.vane.discord.PRESENCE").setPackage("app.vane.discord")
            boundAt = sentAt
            bound = runCatching { app.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT) }.getOrDefault(false)
            // Not installed: forgotten, so it's tried again.
            if (!bound) drop()
        } else {
            send(SHOW, next)
        }
    }

    /** Takes the status down and lets the companion go. */
    private fun drop() {
        if (companion != null) send(CLEAR, null)
        // Asked even after a refusal: Android keeps the connection until it's unbound.
        runCatching { app.unbindService(connection) }
        companion = null
        bound = false
        song = null
    }

    private fun send(what: Int, data: Bundle?) {
        runCatching { companion?.send(Message.obtain(null, what).also { if (data != null) it.data = data }) }
    }

    private companion object {
        const val SHOW = 1
        const val CLEAR = 2
    }
}
