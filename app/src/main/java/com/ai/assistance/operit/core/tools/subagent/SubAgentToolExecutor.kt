package com.ai.assistance.operit.core.tools.subagent

import android.content.Context
import com.ai.assistance.operit.api.chat.EnhancedAIService
import com.ai.assistance.operit.core.chat.hooks.PromptTurn
import com.ai.assistance.operit.core.chat.hooks.PromptTurnKind
import com.ai.assistance.operit.core.tools.StringResultData
import com.ai.assistance.operit.core.tools.ToolExecutor
import com.ai.assistance.operit.data.model.AITool
import com.ai.assistance.operit.data.model.ChatMessage
import com.ai.assistance.operit.data.model.ToolResult
import com.ai.assistance.operit.data.model.ToolValidationResult
import com.ai.assistance.operit.util.AppLogger
import com.ai.assistance.operit.util.stream.Stream
import java.util.UUID
import kotlinx.coroutines.runBlocking

/**
 * 子代理工具。
 *
 * 主 AI 把一段独立子任务派给子代理，子代理在隔离的上下文里自主执行（可以调工具），
 * 完成后只把结论回给主对话。中间过程不进入主对话历史，避免污染主上下文。
 *
 * 与市场插件版的关键区别：这里直接复用 EnhancedAIService，子代理是一等公民——
 * 共享模型配置、工具注册、权限体系，但持有独立的 chatId 与上下文。
 */
class SubAgentToolExecutor(private val context: Context) : ToolExecutor {

    companion object {
        private const val TAG = "SubAgentToolExecutor"
        const val TOOL_NAME = "spawn_subagent"

        /** 子代理最多可用的工具调用次数，防止失控。 */
        private const val MAX_SUBAGENT_TOOL_CALLS = 50
    }

    override fun invoke(tool: AITool): ToolResult {
        val task = tool.parameters.find { it.name == "task" }?.value?.trim().orEmpty()
        if (task.isBlank()) {
            return failure("spawn_subagent requires a non-empty 'task' parameter")
        }

        val role = tool.parameters.find { it.name == "role" }?.value?.trim().orEmpty()
        val expectedOutput =
            tool.parameters.find { it.name == "expected_output" }?.value?.trim().orEmpty()

        // 登记为封闭的独立会话：只存在于内存，不进 Room，因此不会出现在历史侧边栏。
        val session = SubAgentSessionRegistry.create(parentChatId = null, task = task, role = role)

        return try {
            val output = runBlocking { executeSubAgent(session.id, task, role, expectedOutput) }

            if (output.isBlank()) {
                SubAgentSessionRegistry.markFailed(session.id, "子代理未产出任何结论")
                failure("Subagent finished without producing any output")
            } else {
                SubAgentSessionRegistry.markFinished(session.id, output)
                ToolResult(
                    toolName = TOOL_NAME,
                    success = true,
                    result = StringResultData(output),
                )
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Subagent execution failed: ${e.message}", e)
            SubAgentSessionRegistry.markFailed(session.id, e.message ?: e.javaClass.simpleName)
            failure("Subagent execution failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override fun validateParameters(tool: AITool): ToolValidationResult {
        val task = tool.parameters.find { it.name == "task" }?.value
        return if (task.isNullOrBlank()) {
            ToolValidationResult(valid = false, errorMessage = "Missing required parameter: task")
        } else {
            ToolValidationResult(valid = true)
        }
    }

    /**
     * 在独立上下文里执行子任务。
     *
     * 子代理使用一次性 chatId，因此：
     * - 主对话历史不会传入，避免上下文污染
     * - 子代理的中间工具调用不写入主对话
     * - 只有最终结论通过工具结果返回
     *
     * 执行过程实时写入 [SubAgentSessionRegistry]，供胶囊与半屏面板展示。
     */
    private suspend fun executeSubAgent(
        sessionId: String,
        task: String,
        role: String,
        expectedOutput: String,
    ): String {
        val subAgentChatId = "subagent_${UUID.randomUUID().toString().replace("-", "")}"
        val service = EnhancedAIService.getChatInstance(context, subAgentChatId)

        val systemPrompt = buildSubAgentPrompt(role, expectedOutput)

        val history =
            listOf(
                PromptTurn(kind = PromptTurnKind.SYSTEM, content = systemPrompt),
                PromptTurn(kind = PromptTurnKind.USER, content = task),
            )

        // 任务本身作为子代理会话的第一条消息，面板里能看到完整对话起点。
        SubAgentSessionRegistry.appendMessage(
            sessionId,
            ChatMessage(sender = "user", content = task),
        )

        val options =
            EnhancedAIService.SendMessageOptions(
                message = task,
                chatId = subAgentChatId,
                chatHistory = history,
                // 子任务标记会影响提示词组装（精简版系统提示），
                // 但子代理需要完整工具能力，因此这里置 false。
                isSubTask = false,
                enableMemoryAutoUpdate = false,
                stream = true,
                subtaskMaxToolCalls = MAX_SUBAGENT_TOOL_CALLS,
                onToolInvocation = { toolName ->
                    SubAgentSessionRegistry.appendMessage(
                        sessionId,
                        ChatMessage(sender = "tool", content = "调用工具：$toolName"),
                    )
                },
            )

        return collectStreamedText(sessionId, service.sendMessage(options))
    }

    /** 收集流式响应的纯文本部分，同时把增量写入会话供界面展示。 */
    private fun collectStreamedText(sessionId: String, responseStream: Stream<String>): String {
        val builder = StringBuilder()
        val pending = StringBuilder()
        runBlocking {
            responseStream.collect { chunk ->
                builder.append(chunk)
                pending.append(chunk)
                // 按行刷新，避免每个 token 都触发一次 StateFlow 更新。
                if (pending.contains('\n') || pending.length >= 240) {
                    val flushed = pending.toString().trim()
                    if (flushed.isNotBlank()) {
                        SubAgentSessionRegistry.appendMessage(
                            sessionId,
                            ChatMessage(sender = "ai", content = flushed),
                        )
                    }
                    pending.setLength(0)
                }
            }
        }
        val tail = pending.toString().trim()
        if (tail.isNotBlank()) {
            SubAgentSessionRegistry.appendMessage(
                sessionId,
                ChatMessage(sender = "ai", content = tail),
            )
        }
        return stripToolBlocks(builder.toString()).trim()
    }

    /**
     * 去掉工具调用与结果块，只保留模型的自然语言结论。
     *
     * 主 AI 不需要看子代理的工具细节，只需要结论。
     */
    private fun stripToolBlocks(text: String): String {
        if (text.isBlank()) return text
        return text
            .replace(Regex("""<tool[^>]*>[\s\S]*?</tool>"""), "")
            .replace(Regex("""<tool_result[^>]*>[\s\S]*?</tool_result>"""), "")
            .replace(Regex("""<tool_result[^>]*/>"""), "")
    }

    private fun buildSubAgentPrompt(role: String, expectedOutput: String): String {
        return buildString {
            appendLine("你是一个子代理，负责在隔离上下文中独立完成交给你的子任务。")
            appendLine()
            appendLine("工作方式：")
            appendLine("  1. 理解任务，必要时使用可用工具收集信息、验证假设。")
            appendLine("  2. 独立完成，不要向用户提问，不要等待进一步指示。")
            appendLine("  3. 完成后只输出结论，不要复述执行过程，不要罗列工具调用细节。")
            appendLine()
            if (role.isNotBlank()) {
                appendLine("你的角色定位：$role")
                appendLine()
            }
            appendLine("输出要求：")
            if (expectedOutput.isNotBlank()) {
                appendLine("  $expectedOutput")
            } else {
                appendLine("  直接给出任务完成后的结论、关键发现，或需要主代理知道的问题。")
                appendLine("  保持简洁，不要长篇复述。")
            }
            appendLine()
            appendLine("注意：你的输出会作为工具结果回给主代理。主代理看不到你的中间步骤，只看到你最终结论。")
        }.trim()
    }

    private fun failure(message: String): ToolResult =
        ToolResult(
            toolName = TOOL_NAME,
            success = false,
            result = StringResultData(""),
            error = message,
        )

    /** 工具描述，注入系统提示词。 */
    fun describe(): String {
        return """
            把一个独立子任务派给子代理执行，只把结论带回当前对话。

            为什么用：子任务通常要读很多文件、跑很多次工具。如果全部在当前对话里做，
            中间结果会把上下文塞满。派给子代理后，这些过程在隔离上下文里发生，
            当前对话只收到一行结论。

            何时使用：
              - 需要大规模搜索、批量读取、跨多个文件比对，且只需要结论
              - 一个可以完全独立完成、不需要中途向用户确认的子任务
              - 想并行推进多条互不依赖的线索

            何时不用：
              - 简单的一两步操作，直接做更快
              - 需要用户中途决策的任务（子代理无法向用户提问）
              - 需要看到中间过程才能判断的任务

            参数：
              task             必填，要子代理完成的任务，写清楚目标与判定标准
              role             可选，子代理的角色定位，例如「代码审查者」「资料检索员」
              expected_output  可选，期望的输出形态，例如「列出命中的文件与行号」

            子代理有完整的工具能力，但无法向用户提问。它只返回最终结论。
        """.trimIndent()
    }
}