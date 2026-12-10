package com.ai.assistance.operit.core.chat

import com.ai.assistance.operit.core.chat.hooks.PromptTurn
import com.ai.assistance.operit.core.chat.hooks.PromptTurnKind
import com.ai.assistance.operit.util.AppLogger

/**
 * 失败 attempt 过滤器。
 *
 * 借鉴 DeepSeek Harness 的 assistant/attempt 设计：失败、重试、取消、流错误的 attempt
 * 只记日志，不进入模型历史。本过滤器在历史送入 provider 前剔除这些无效 turn，
 * 避免它们占用上下文并在后续轮次被模型重复看到。
 *
 * 核心约束是工具调用链完整性：剔除 assistant/tool_call 时，它对应的 tool_result 必须一并
 * 剔除，否则 OpenAI / Claude 协议会因孤立的 tool result 直接报 400。
 */
object FailedAttemptFilter {
    private const val TAG = "FailedAttemptFilter"

    /** 标记为失败 attempt 的 metadata 键。 */
    private val FAILURE_METADATA_KEYS =
        setOf(
            "streamError",
            "stream_error",
            "cancelled",
            "canceled",
            "timeout",
            "failed",
            "error",
        )

    /**
     * 过滤出可以送入模型的历史。
     *
     * @param turns 原始历史
     * @return 剔除失败 attempt 后的历史；顺序保持不变
     */
    fun filterForModelHistory(turns: List<PromptTurn>): List<PromptTurn> {
        if (turns.isEmpty()) {
            return turns
        }

        val removedIndices = mutableSetOf<Int>()

        turns.forEachIndexed { index, turn ->
            when (turn.kind) {
                PromptTurnKind.ASSISTANT -> {
                    if (isFailedAssistantTurn(turn)) {
                        removedIndices += index
                    }
                }

                PromptTurnKind.TOOL_CALL -> {
                    if (isFailedToolCallTurn(turn) || !hasFollowingToolResult(turns, index)) {
                        removedIndices += index
                    }
                }

                PromptTurnKind.TOOL_RESULT -> {
                    // tool_result 必须有配对的 tool_call。配对被剔除时，result 也要跟着剔除。
                    if (!hasPrecedingToolCall(turns, index, removedIndices)) {
                        removedIndices += index
                    }
                }

                // SYSTEM / USER / SUMMARY 永不剔除。
                PromptTurnKind.SYSTEM,
                PromptTurnKind.USER,
                PromptTurnKind.SUMMARY -> Unit
            }
        }

        if (removedIndices.isEmpty()) {
            return turns
        }

        AppLogger.d(
            TAG,
            "Filtered ${removedIndices.size} failed attempt turn(s) from model history"
        )

        return turns.filterIndexed { index, _ -> index !in removedIndices }
    }

    /** 空回复或显式标记失败的 assistant turn。 */
    private fun isFailedAssistantTurn(turn: PromptTurn): Boolean {
        if (turn.content.isBlank()) {
            return true
        }
        return hasFailureMetadata(turn)
    }

    /** 显式标记失败的 tool_call turn。 */
    private fun isFailedToolCallTurn(turn: PromptTurn): Boolean = hasFailureMetadata(turn)

    private fun hasFailureMetadata(turn: PromptTurn): Boolean =
        turn.metadata.keys.any { key ->
            FAILURE_METADATA_KEYS.any { candidate -> key.equals(candidate, ignoreCase = true) }
        }

    /**
     * tool_call 之后必须存在未被剔除的 tool_result。
     *
     * 没有配对结果的 tool_call 会让 provider 判定协议不完整，必须整对剔除。
     */
    private fun hasFollowingToolResult(turns: List<PromptTurn>, callIndex: Int): Boolean {
        for (i in callIndex + 1 until turns.size) {
            when (turns[i].kind) {
                PromptTurnKind.TOOL_RESULT -> return true
                // 遇到下一个 tool_call 或 assistant 说明本调用已结束且无结果。
                PromptTurnKind.TOOL_CALL,
                PromptTurnKind.ASSISTANT -> return false
                else -> Unit
            }
        }
        return false
    }

    /**
     * tool_result 之前必须存在未被剔除的 tool_call。
     *
     * [removedIndices] 是当前已判定要剔除的下标集合，包含被剔除的 tool_call。
     */
    private fun hasPrecedingToolCall(
        turns: List<PromptTurn>,
        resultIndex: Int,
        removedIndices: Set<Int>
    ): Boolean {
        for (i in resultIndex - 1 downTo 0) {
            if (i in removedIndices) continue
            when (turns[i].kind) {
                PromptTurnKind.TOOL_CALL -> return true
                PromptTurnKind.ASSISTANT -> return false
                else -> Unit
            }
        }
        return false
    }
}