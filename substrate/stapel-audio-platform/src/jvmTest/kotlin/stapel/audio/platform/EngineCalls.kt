package stapel.audio.platform

import kotlinx.coroutines.runBlocking
import stapel.audio.AudioFailure
import stapel.audio.AudioHandle
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineFactory
import stapel.audio.engine.PlayerEngineOpen
import stapel.audio.engine.RecorderEngine

/** The engine SPI suspends; these device tests drive it from a plain thread. */
fun PlayerEngineFactory.openNow(path: String, events: PlayerEngineEvents): PlayerEngineOpen = runBlocking { open(AudioHandle(path), events) }

fun RecorderEngine.startNow(path: String): AudioFailure? = runBlocking { start(AudioHandle(path)) }

fun RecorderEngine.stopNow(): Boolean = runBlocking { stop() }
