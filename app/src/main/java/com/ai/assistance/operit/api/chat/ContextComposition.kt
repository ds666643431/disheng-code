package com.ai.assistance.operit.api.chat

import com.ai.assistance.operit.core.chat.hooks.PromptTurn
import com.ai.assistance.operit.core.chat.hooks.PromptTurnKind
import com.ai.assistance.operit.data.model.ToolPrompt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 上下文构成分类。
 *
 * 上游只统计上下文总量，看不出钱花在哪。这里按语义把上下文拆成几类，
 * 用于在统计面板里画分布条。
 */
enum class ContextCategory {
    /** 系统提示词：角色设定、行为约束、工具说明等。 */
    SYSTEM_PROMPT,

    /** 工具定义：发给模型的 tool schema。 */
    TOOL_DEFINITIONS,

    /** 会话历史：用户与 AI 的消息正文。 */
    CONVERSATION,

    /** 工具结果：tool_result 内容。 */
    TOOL_RESULTS,

    /** 其他：历史摘要、附件等无法归入上述类别的内容。 */
    OTHER,
}

/**
 * 上下文构成快照。
 *
 * 各项为估算的 token 数；[total] 为各项之和，与 provider 返回的真实总量可能有偏差。
 */
data class ContextComposition(
    val systemPrompt: Long = 0L,
    val toolDefinitions: Long = 0L,
    val conversation: Long = 0L,
    val toolResults: Long = 0L,
    val other: Long = 0L,
) {
    val total: Long
        get() = systemPrompt + toolDefinitions + conversation + toolResults + other

    fun of(category: ContextCategory): Long =
        when (category) {
            ContextCategory.SYSTEM_PROMPT -> systemPrompt
            ContextCategory.TOOL_DEFINITIONS -> toolDefinitions
            ContextCategory.CONVERSATION -> conversation
            ContextCategory.TOOL_RESULTS -> toolResults
            ContextCategory.OTHER -> other
        }

    /** 某一项占总体的比例，total 为 0 时返回 0。 */
    fun ratioOf(category: ContextCategory): Float {
        val sum = total
        if (sum <= 0L) return 0f
        return (of(category).toDouble() / sum.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        val EMPTY = ContextComposition()
    }
}

/**
 * 缓存命中统计。
 *
 * 命中率 = 缓存命中输入 / 总输入。走中转站时通常为 0，只有直连支持 prompt cache 的
 * 官方 API 才有意义。
 */
data class CacheStats(
    val lastRequestInput: Long = 0L,
    val lastRequestCached: Long = 0L,
    val cumulativeInput: Long = 0L,
    val cumulativeCached: Long = 0L,
) {
    /** 最近一次请求的缓存命中率，0..1。 */
    val lastHitRate: Float
        get() =
            if (lastRequestInput <= 0L) 0f
            else (lastRequestCached.toDouble() / lastRequestInput.toDouble()).toFloat().coerceIn(0f, 1f)

    /** 累计缓存命中率，0..1。 */
    val cumulativeHitRate: Float
        get() =
            if (cumulativeInput <= 0L) 0f
            else (cumulativeCached.toDouble() / cumulativeInput.toDouble()).toFloat().coerceIn(0f, 1f)
}

/**
 * 上下文构成计量器。
 *
 * 估算口径是「字符数 / 3.2」，对中英混合文本的 token 量级够用；
 * 精确总量仍以 provider 返回的 usage 为准，这里只负责给出相对分布。
 */
object ContextCompositionTracker {
    private const val CHARS_PER_TOKEN = 3.2

    private val _composition = MutableStateFlow(ContextComposition.EMPTY)
    val composition = _composition.asStateFlow()

    private val _cacheStats = MutableStateFlow(CacheStats())
    val cacheStats = _cacheStats.asStateFlow()

    /**
     * 记录一次请求的缓存命中情况。
     *
     * 命中率 = 缓存命中输入 / 总输入。走中转站时通常为 0，直连官方 API 才有意义。
     */
    fun recordCacheUsage(inputTokens: Long, cachedInputTokens: Long) {
        val safeInput = inputTokens.coerceAtLeast(0L)
        val safeCached = cachedInputTokens.coerceIn(0L, safeInput)
        _cacheStats.value =
            CacheStats(
                lastRequestInput = safeInput,
                lastRequestCached = safeCached,
                cumulativeInput = _cacheStats.value.cumulativeInput + safeInput,
                cumulativeCached = _cacheStats.value.cumulativeCached + safeCached,
            )
    }

    /**
     * 依据即将发送的历史与工具列表重新计算构成。
     *
     * @param history 已组装好的请求历史
     * @param availableTools 本次请求附带的工具定义
     */
    fun update(history: List<PromptTurn>, availableTools: List<ToolPrompt>?) {
        var systemPrompt = 0L
        var conversation = 0L
        var toolResults = 0L
        var other = 0L

        for (turn in history) {
            val tokens = estimateTokens(turn.content)
            if (tokens <= 0L) continue
            when (turn.kind) {
                PromptTurnKind.SYSTEM -> systemPrompt += tokens
                PromptTurnKind.USER,
                PromptTurnKind.ASSISTANT -> conversation += tokens
                PromptTurnKind.TOOL_RESULT -> toolResults += tokens
                PromptTurnKind.TOOL_CALL -> other += tokens
                PromptTurnKind.SUMMARY -> other += tokens
            }
        }

        val toolDefinitions =
            availableTools?.sumOf { tool ->
                estimateTokens(tool.name) +
                    estimateTokens(tool.description) +
                    estimateTokens(tool.parameters) +
                    estimateTokens(tool.details) +
                    estimateTokens(tool.notes)
            } ?: 0L

        _composition.value =
            ContextComposition(
                systemPrompt = systemPrompt,
                toolDefinitions = toolDefinitions,
                conversation = conversation,
                toolResults = toolResults,
                other = other,
            )
    }

    /** 清空统计，用于会话切换或重置。 */
    fun reset() {
        _composition.value = ContextComposition.EMPTY
        _cacheStats.value = CacheStats()
    }

    private fun estimateTokens(text: String?): Long {
        if (text.isNullOrEmpty()) return 0L
        return (text.length / CHARS_PER_TOKEN).toLong().coerceAtLeast(1L)
    }
}