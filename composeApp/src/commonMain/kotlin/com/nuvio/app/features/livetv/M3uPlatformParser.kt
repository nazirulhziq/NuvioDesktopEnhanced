package com.nuvio.app.features.livetv

internal fun parseM3uPlaylist(
    payload: String,
    playlist: LiveTvPlaylist? = null,
): List<LiveTvChannel> = parseM3uPlaylistForPlatform(payload, playlist)

internal expect fun parseM3uPlaylistForPlatform(
    payload: String,
    playlist: LiveTvPlaylist?,
): List<LiveTvChannel>
