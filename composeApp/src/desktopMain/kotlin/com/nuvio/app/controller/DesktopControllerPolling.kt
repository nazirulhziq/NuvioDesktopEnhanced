package com.nuvio.app.controller

internal const val CONTROLLER_POLL_INTERVAL_MS = 8L
internal const val CONTROLLER_RESCAN_INTERVAL_MS = 1_000L

internal fun controllerPollDelayMillis(hasController: Boolean, millisUntilScan: Long): Long =
    if (hasController) CONTROLLER_POLL_INTERVAL_MS
    else millisUntilScan.coerceIn(1L, CONTROLLER_RESCAN_INTERVAL_MS)

// SDL_GameControllerGetAxis reports triggers from 0 to 32767.
internal fun isSdlTriggerPressed(axis: Short): Boolean = axis / 32767f >= 0.55f
