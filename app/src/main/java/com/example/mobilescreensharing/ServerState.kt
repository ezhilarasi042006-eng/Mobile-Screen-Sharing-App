package com.example.mobilescreensharing

/**
 * Minimal shared status so MainActivity can reflect whether the local web
 * server is actually up, without needing a full bindService() connection to
 * [LocalServerService].
 */
object ServerState {
    @Volatile
    var isRunning: Boolean = false

    @Volatile
    var port: Int = 0

    @Volatile
    var lastError: String? = null
}
