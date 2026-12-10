package com.ai.assistance.operit.core.tools

import com.ai.assistance.operit.data.model.ToolResult
import com.ai.assistance.operit.util.AppLogger
import com.ai.assistance.operit.util.OperitPaths
import java.io.File
import java.security.MessageDigest

/**
 * 工具结果熔断器。
 *
 * 借鉴 MiniMax Code 的 tool-result-compaction：单个工具结果进入模型历史前限制体积，
 * 超限内容落盘，只把摘要与恢复路径回给模型，避免大输出（整文件、网页全文、终端长日志）
 * 直接占用上下文。
 *
 * 与上游一致的两个阈值：
 * - 普通工具结果 64 KiB
 * - MCP 原始细节 32 KiB
 */
object ToolResultCompactor {
    private const val TAG = "ToolResultCompactor"

    /** 单个工具结果进入历史前的字节上限。 */
    const val MAX_INLINE_BYTES = 64 * 1024

    /** MCP 原始细节进入历史前的字节上限。 */
    const val MCP_DETAILS_MAX_INLINE_BYTES = 32 * 1024

    /** 摘要保留的头部字节数。 */
    private const val HEAD_BYTES = 2 * 1024

    /** 摘要保留的尾部字节数。 */
    private const val TAIL_BYTES = 1 * 1024

    private const val RESULT_DIR_NAME = "tool_results"

    /**
     * 不做熔断的工具。
     *
     * read_file：模型明确要求读全文，截断后只会引发重复读取。
     * 写操作：结果必须完整，否则模型无法确认写入内容。
     * visit_web：自身已通过 persistVisitContentIfNeeded 处理。
     */
    private val EXEMPT_TOOL_NAMES =
        setOf(
            "read_file",
            "write_file",
            "apply_file",
            "visit_web",
        )

    /**
     * 对工具结果做体积熔断。
     *
     * @param result 原始工具结果
     * @param isMcpDetail 是否为 MCP 原始细节（使用更严格的阈值）
     * @return 未超限或命中豁免时返回原对象；超限时返回只含摘要与落盘路径的新结果
     */
    fun compact(result: ToolResult, isMcpDetail: Boolean = false): ToolResult {
        if (result.toolName in EXEMPT_TOOL_NAMES) {
            return result
        }

        val payload = result.result.toString()
        val limit = if (isMcpDetail) MCP_DETAILS_MAX_INLINE_BYTES else MAX_INLINE_BYTES
        val payloadBytes = payload.toByteArray(Charsets.UTF_8).size

        if (payloadBytes <= limit) {
            return result
        }

        val persistedPath = persist(result.toolName, payload)
        if (persistedPath == null) {
            // 落盘失败时不能丢内容，退回硬截断，保证工具链不中断。
            AppLogger.w(TAG, "Failed to persist oversized tool result, falling back to truncation")
            return result.copy(result = StringResultData(hardTruncate(payload, limit)))
        }

        AppLogger.d(
            TAG,
            "Compacted tool result: tool=${result.toolName}, original=${payloadBytes}B, " +
                "limit=${limit}B, path=$persistedPath"
        )

        return result.copy(result = StringResultData(buildSummary(payload, payloadBytes, persistedPath)))
    }

    /** 把完整结果写入磁盘，返回可供模型读取的绝对路径；失败返回 null。 */
    private fun persist(toolName: String, payload: String): String? {
        return try {
            val dir = File(OperitPaths.cleanOnExitPathSdcard(), RESULT_DIR_NAME)
            if (!dir.exists() && !dir.mkdirs()) {
                return null
            }
            val digest = MessageDigest.getInstance("SHA-1")
            val hash =
                digest.digest(payload.toByteArray(Charsets.UTF_8))
                    .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            val safeToolName = toolName.replace(Regex("[^A-Za-z0-9_.-]"), "_")
            val file = File(dir, "${safeToolName}_$hash.txt")
            if (!file.exists()) {
                file.writeText(payload, Charsets.UTF_8)
            }
            file.absolutePath
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to persist tool result: ${e.message}", e)
            null
        }
    }

    /** 构造给模型的摘要：头部 + 省略标记 + 尾部 + 落盘路径与恢复指引。 */
    private fun buildSummary(payload: String, totalBytes: Int, path: String): String {
        val head = safeHead(payload, HEAD_BYTES)
        val tail = safeTail(payload, TAIL_BYTES)
        return buildString {
            appendLine("[结果过大已落盘] 完整内容: $path")
            appendLine("原始大小: $totalBytes 字节，已截断为头部 ${head.length} 字符 + 尾部 ${tail.length} 字符。")
            appendLine("需要全文时用 read_file 分段读取该路径；需要检索时用 grep_code 搜该路径。")
            appendLine()
            appendLine("--- 头部 ---")
            appendLine(head)
            appendLine()
            appendLine("--- 中间内容已省略 ---")
            appendLine()
            appendLine("--- 尾部 ---")
            appendLine(tail)
        }
    }

    /** 落盘失败时的兜底：直接按字节上限截断。 */
    private fun hardTruncate(payload: String, limit: Int): String {
        val head = safeHead(payload, limit)
        return buildString {
            appendLine("[结果过大已截断] 原始大小: ${payload.toByteArray(Charsets.UTF_8).size} 字节。")
            appendLine("落盘失败，仅保留前 ${head.length} 字符。")
            appendLine()
            append(head)
        }
    }

    /**
     * 按字节上限取头部，且不切断多字节字符。
     *
     * 按字符数截断会让 UTF-8 中文内容超限，按字节硬切会产出半个字符。
     */
    private fun safeHead(payload: String, maxBytes: Int): String {
        if (payload.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            return payload
        }
        var bytes = 0
        val builder = StringBuilder()
        for (ch in payload) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (bytes + chBytes > maxBytes) break
            builder.append(ch)
            bytes += chBytes
        }
        return builder.toString()
    }

    /** 按字节上限取尾部，同样不切断多字节字符。 */
    private fun safeTail(payload: String, maxBytes: Int): String {
        if (payload.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            return payload
        }
        var bytes = 0
        val builder = StringBuilder()
        for (ch in payload.reversed()) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (bytes + chBytes > maxBytes) break
            builder.append(ch)
            bytes += chBytes
        }
        return builder.reverse().toString()
    }
}