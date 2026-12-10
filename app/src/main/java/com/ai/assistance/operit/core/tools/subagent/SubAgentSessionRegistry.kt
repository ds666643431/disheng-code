package com.ai.assistance.operit.core.tools.subagent

import com.ai.assistance.operit.data.model.ChatMessage
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 子代理运行状态。 */
enum class SubAgentState {
    /** 正在执行。 */
    RUNNING,

    /** 已完成，结论已回给主 AI。 */
    FINISHED,

    /** 执行失败。 */
    FAILED,
}

/**
 * 一次子代理会话。
 *
 * 会话内容只存在于内存，从不写入 Room，因此不会出现在对话历史侧边栏。
 * 生命周期为单次：任务结束后由 [SubAgentSessionRegistry.destroy] 清理。
 */
data class SubAgentSession(
    val id: String,
    val parentChatId: String?,
    val task: String,
    val role: String?,
    val state: SubAgentState,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val messages: List<ChatMessage> = emptyList(),
    val conclusion: String? = null,
    val error: String? = null,
) {
    val durationMs: Long
        get() = (finishedAtMs ?: System.currentTimeMillis()) - startedAtMs
}

/**
 * 子代理会话注册表。
 *
 * 刻意不落库：Operit 的历史侧边栏直接消费 Room 的 `getAllChats()`，
 * 任何写入数据库的会话都会出现在侧边栏。子代理会话是「封闭独立会话」，
 * 因此只保留在内存里，任务结束即销毁。
 */
object SubAgentSessionRegistry {
    private const val TAG = "SubAgentSessionRegistry"

    /** 保留已完成会话的时间窗口，供用户事后查看；超时后自动销毁。 */
    private const val FINISHED_RETENTION_MS = 5 * 60 * 1000L

    private val _sessions = MutableStateFlow<List<SubAgentSession>>(emptyList())
    val sessions = _sessions.asStateFlow()

    /** 当前正在运行的子代理数量。 */
    val runningCount: Int
        get() = _sessions.value.count { it.state == SubAgentState.RUNNING }

    /** 创建并登记一个运行中的子代理会话。 */
    fun create(parentChatId: String?, task: String, role: String?): SubAgentSession {
        val session =
            SubAgentSession(
                id = "subagent_${UUID.randomUUID().toString().replace("-", "")}",
                parentChatId = parentChatId,
                task = task,
                role = role,
                state = SubAgentState.RUNNING,
                startedAtMs = System.currentTimeMillis(),
            )
        _sessions.update { current -> current + session }
        return session
    }

    /** 追加一条消息到子代理会话，用于界面实时展示执行过程。 */
    fun appendMessage(sessionId: String, message: ChatMessage) {
        _sessions.update { current ->
            current.map { session ->
                if (session.id == sessionId) session.copy(messages = session.messages + message)
                else session
            }
        }
    }

    /** 标记会话完成。 */
    fun markFinished(sessionId: String, conclusion: String) {
        updateState(sessionId, SubAgentState.FINISHED, conclusion = conclusion)
    }

    /** 标记会话失败。 */
    fun markFailed(sessionId: String, error: String) {
        updateState(sessionId, SubAgentState.FAILED, error = error)
    }

    private fun updateState(
        sessionId: String,
        state: SubAgentState,
        conclusion: String? = null,
        error: String? = null,
    ) {
        _sessions.update { current ->
            current.map { session ->
                if (session.id != sessionId) {
                    session
                } else {
                    session.copy(
                        state = state,
                        finishedAtMs = System.currentTimeMillis(),
                        conclusion = conclusion ?: session.conclusion,
                        error = error ?: session.error,
                    )
                }
            }
        }
    }

    /** 立即销毁一个会话。 */
    fun destroy(sessionId: String) {
        _sessions.update { current -> current.filterNot { it.id == sessionId } }
    }

    /** 清理超时的已完成会话，避免内存堆积。 */
    fun purgeExpired(now: Long = System.currentTimeMillis()) {
        _sessions.update { current ->
            current.filter { session ->
                val finishedAt = session.finishedAtMs ?: return@filter true
                state(session) == SubAgentState.RUNNING || now - finishedAt < FINISHED_RETENTION_MS
            }
        }
    }

    private fun state(session: SubAgentSession) = session.state

    fun get(sessionId: String): SubAgentSession? = _sessions.value.firstOrNull { it.id == sessionId }

    fun clearAll() {
        _sessions.value = emptyList()
    }
}