package com.honk.color.service

import com.honk.color.RootResult
import com.honk.color.RootRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Serializes every privileged operation. This is an in-process control plane,
 * not another daemon: boxctl alone owns honk-core and routing-rule lifecycles.
 */
object HonkServiceController {
    private val operationMutex = Mutex()

    suspend fun installRuntime(): RootResult = execute { RootRuntime.installRuntime() }
    suspend fun status(): RootResult = execute { RootRuntime.status() }
    suspend fun start(): RootResult = execute { RootRuntime.start() }
    suspend fun stop(): RootResult = execute { RootRuntime.stop() }
    suspend fun restart(): RootResult = execute { RootRuntime.restart() }
    suspend fun readConfig(): RootResult = execute { RootRuntime.readConfig() }
    suspend fun saveConfig(content: String): RootResult = execute { RootRuntime.saveConfig(content) }
    suspend fun validateConfig(content: String): RootResult = execute { RootRuntime.validateConfig(content) }
    suspend fun readLogs(source: String = "all"): RootResult = execute { RootRuntime.readLogs(source) }
    suspend fun readWifiSettings(): Pair<RootResult, com.honk.color.WifiServiceSettings> =
        operationMutex.withLock { withContext(Dispatchers.IO) { RootRuntime.readWifiSettings() } }

    suspend fun saveWifiSettings(settings: com.honk.color.WifiServiceSettings): RootResult =
        execute { RootRuntime.saveWifiSettings(settings) }

    private suspend fun execute(operation: () -> RootResult): RootResult =
        operationMutex.withLock {
            withContext(Dispatchers.IO) { operation() }
        }
}
