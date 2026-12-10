package com.nuvio.app.features.livetv

internal actual fun parseM3uPlaylistForPlatform(
    payload: String,
    playlist: LiveTvPlaylist?,
): List<LiveTvChannel> = parseM3uPlaylistKotlin(payload, playlist)
