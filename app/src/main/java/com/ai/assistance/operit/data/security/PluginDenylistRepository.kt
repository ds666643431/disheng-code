package com.ai.assistance.operit.data.security

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable

/**
 * 插件黑名单占位实现。
 *
 * 原始实现会从 https://operit.app/plugin-denylist/latest.json 拉取一份 SHA-256 封禁列表，
 * 并在 PackageManager 导入插件时按文件哈希拒绝导入。本地二改版本移除了整套远程封禁机制：
 * 应用不再联网拉取任何封禁列表，也不会因为远程条目而拒绝导入插件。
 *
 * 保留类名与被调用的公开方法签名，避免调用方（OperitApp、PackageManager）改动。
 */
@Serializable
data class PluginDenylistEntry(
    val sha256: String = "",
    val note: String? = null
)

class PluginDenylistRepository(
    @Suppress("UNUSED_PARAMETER") context: Context,
    @Suppress("UNUSED_PARAMETER") private val pointerUrl: String = DEFAULT_POINTER_URL
) {
    /**
     * 不再从远程拉取封禁列表。
     *
     * @return 恒为 false，表示没有刷新任何远程数据。
     */
    suspend fun refreshFromRemote(): Boolean = false

    /**
     * 不再拦截任何插件文件。
     *
     * @return 恒为 null，表示该文件未命中黑名单。
     */
    @Suppress("UNUSED_PARAMETER")
    fun findDeniedImport(file: File): PluginDenylistEntry? = null

    /**
     * 黑名单缓存已不存在，签名恒定。
     *
     * 该值参与 PackageManager 的外部包扫描签名计算，保持稳定字符串可避免无意义的重复扫描。
     */
    fun cacheSignature(): String = "disabled"

    companion object {
        const val DEFAULT_POINTER_URL = ""
    }
}