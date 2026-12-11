package com.nuvio.app.features.livetv

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger

internal actual fun parseM3uPlaylistForPlatform(
    payload: String,
    playlist: LiveTvPlaylist?,
): List<LiveTvChannel> = DesktopM3uParser.parse(payload, playlist)

internal object DesktopM3uParser {
    private val mode = System.getProperty("nuvio.m3u.rust")
    private val logger = Logger.getLogger(DesktopM3uParser::class.java.name)
    private val loggedMismatch = AtomicBoolean()
    private val loggedNativeError = AtomicBoolean()
    private val nativeAvailable by lazy {
        try {
            com.nuvio.app.features.livetv.WindowsPilot.load("m3u_playlist")
            true
        } catch (_: UnsatisfiedLinkError) {
            warnOnce("Rust M3U parser library is unavailable. Using Kotlin.")
            false
        } catch (_: SecurityException) {
            warnOnce("Rust M3U parser library could not be loaded. Using Kotlin.")
            false
        }
    }

    fun parse(payload: String, playlist: LiveTvPlaylist?): List<LiveTvChannel> {
        val before = System.nanoTime()
        if (mode != "on" && mode != "shadow") return parseM3uPlaylistKotlin(payload, playlist).also { WindowsPilot.record("M3U", "Kotlin", before) }
        val parsed = parseWithRust(payload, playlist)
        if (mode == "on" && parsed != null) return parsed.also { WindowsPilot.record("M3U", "Rust", before) }
        val original = parseM3uPlaylistKotlin(payload, playlist)
        if (parsed != null && parsed != original && loggedMismatch.compareAndSet(false, true)) {
            logger.warning("Rust M3U parser returned different channels in shadow mode.")
        }
        WindowsPilot.record("M3U", if (parsed == null) "fallback" else "shadow", before)
        return original
    }

    internal fun parseWithRust(payload: String, playlist: LiveTvPlaylist?): List<LiveTvChannel>? {
        if (!nativeAvailable) return null
        return try {
            val bytes = payload.encodeToByteArray(throwOnInvalidSequence = true)
            parseNative(bytes)?.let { decodeChannels(it, playlist) }
        } catch (_: CharacterCodingException) {
            null
        } catch (_: UnsatisfiedLinkError) {
            warnOnce("Rust M3U parser entry point is unavailable. Using Kotlin.")
            null
        } catch (_: BufferUnderflowException) {
            warnOnce("Rust M3U parser returned an incomplete response. Using Kotlin.")
            null
        } catch (_: IllegalArgumentException) {
            warnOnce("Rust M3U parser returned an invalid response. Using Kotlin.")
            null
        }
    }

    private fun decodeChannels(bytes: ByteArray, playlist: LiveTvPlaylist?): List<LiveTvChannel> {
        val input = ByteBuffer.wrap(bytes)
        fun readString(): String {
            val length = input.int
            require(length in 0..input.remaining())
            val value = String(bytes, input.position(), length, Charsets.UTF_8)
            input.position(input.position() + length)
            return value
        }

        return buildList {
            while (input.hasRemaining()) {
                val index = input.int
                require(index >= 0)
                val name = readString()
                val url = readString()
                val logo = readString().ifEmpty { null }
                val group = readString().ifEmpty { null }
                val epg = readString().ifEmpty { null }
                val streamType = readString().ifEmpty { null }
                val headerCount = input.int
                require(headerCount in 0..(input.remaining() / (2 * Int.SIZE_BYTES)))
                val headers = buildMap {
                    putAll(defaultLiveTvStreamHeaders(url))
                    repeat(headerCount) { put(readString(), readString()) }
                }
                add(LiveTvChannel(
                    id = stableChannelId(url, index),
                    name = name,
                    streamUrl = url,
                    logoUrl = logo,
                    group = group,
                    playlistId = playlist?.id,
                    playlistName = playlist?.name,
                    headers = headers,
                    streamType = streamType,
                    epgId = epg,
                ))
            }
        }
    }

    private fun warnOnce(message: String) {
        if (loggedNativeError.compareAndSet(false, true)) logger.warning(message)
    }

    @JvmStatic
    private external fun parseNative(payload: ByteArray): ByteArray?
}
