package com.ai.assistance.operit.core.tools.interaction

import android.content.Context
import android.os.Looper
import com.ai.assistance.operit.core.tools.StringResultData
import com.ai.assistance.operit.core.tools.ToolExecutor
import com.ai.assistance.operit.data.model.AITool
import com.ai.assistance.operit.data.model.ToolResult
import com.ai.assistance.operit.data.model.ToolValidationResult
import com.ai.assistance.operit.ui.interaction.AskUserCoordinator
import com.ai.assistance.operit.ui.interaction.AskUserOption
import com.ai.assistance.operit.ui.interaction.AskUserResult
import com.ai.assistance.operit.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 交互式提问工具。
 *
 * 模型调用后，界面弹出选项供用户点选或自由输入，结果回灌给模型继续推理。
 * 与市场插件不同，这是原生实现：走 AskUserCoordinator 的挂起通道，
 * UI 直接订阅 pendingRequest 渲染，不依赖 JS 沙盒。
 */
class AskUserToolExecutor(private val context: Context) : ToolExecutor {

    companion object {
        private const val TAG = "AskUserToolExecutor"
        const val TOOL_NAME = "ask_user"
    }

    override fun invoke(tool: AITool): ToolResult {
        val question =
            tool.parameters.find { it.name == "question" }?.value?.trim().orEmpty()
        if (question.isBlank()) {
            return failure("ask_user requires a non-empty 'question' parameter")
        }

        val options = parseOptions(tool.parameters.find { it.name == "options" }?.value)
        val allowMultiple =
            tool.parameters.find { it.name == "allow_multiple" }?.value?.toBooleanStrictOrNull()
                ?: false
        val allowCustomInput =
            tool.parameters.find { it.name == "allow_custom_input" }?.value
                ?.toBooleanStrictOrNull()
                ?: true
        val placeholder =
            tool.parameters.find { it.name == "placeholder" }?.value?.takeIf { it.isNotBlank() }

        return try {
            // ToolExecutor.invoke 是同步签名，而等待答复是挂起操作。
            // 这里必须先切到独立线程再 runBlocking：若当前已在主线程上，
            // 阻塞会让主线程无法执行 AskUserCoordinator 投递的弹窗任务，形成死锁。
            val result =
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    runBlocking(Dispatchers.IO) {
                        AskUserCoordinator.awaitAnswer(
                            context = context,
                            question = question,
                            options = options,
                            allowMultiple = allowMultiple,
                            allowCustomInput = allowCustomInput,
                            placeholder = placeholder,
                        )
                    }
                } else {
                    runBlocking {
                        AskUserCoordinator.awaitAnswer(
                            context = context,
                            question = question,
                            options = options,
                            allowMultiple = allowMultiple,
                            allowCustomInput = allowCustomInput,
                            placeholder = placeholder,
                        )
                    }
                }

            ToolResult(
                toolName = TOOL_NAME,
                success = result !is AskUserResult.TimedOut,
                result = StringResultData(result.toModelText()),
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "ask_user failed: ${e.message}", e)
            failure("ask_user failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override fun validateParameters(tool: AITool): ToolValidationResult {
        val question = tool.parameters.find { it.name == "question" }?.value
        return if (question.isNullOrBlank()) {
            ToolValidationResult(valid = false, errorMessage = "Missing required parameter: question")
        } else {
            ToolValidationResult(valid = true)
        }
    }

    private fun failure(message: String): ToolResult =
        ToolResult(
            toolName = TOOL_NAME,
            success = false,
            result = StringResultData(""),
            error = message,
        )

    /**
     * 解析选项。
     *
     * 接受两种写法，降低模型输出格式的耦合：
     * - JSON 数组：`[{"label":"A","description":"..."}, ...]` 或 `["A","B"]`
     * - 换行分隔：每行一个选项，可用 `|` 分隔 label 与 description
     */
    private fun parseOptions(raw: String?): List<AskUserOption> {
        val text = raw?.trim().orEmpty()
        if (text.isBlank()) {
            return emptyList()
        }

        if (text.startsWith("[")) {
            return runCatching { parseJsonOptions(text) }.getOrElse { parseLineOptions(text) }
        }
        return parseLineOptions(text)
    }

    private fun parseJsonOptions(text: String): List<AskUserOption> {
        val token = JSONTokener(text).nextValue()
        if (token !is JSONArray) {
            return emptyList()
        }
        val options = mutableListOf<AskUserOption>()
        for (index in 0 until token.length()) {
            when (val item = token.opt(index)) {
                is JSONObject -> {
                    val label = item.optString("label").trim().ifBlank { return emptyList() }
                    val description = item.optString("description").trim().takeIf { it.isNotBlank() }
                    options += AskUserOption(label = label, description = description)
                }
                is String -> {
                    val label = item.trim()
                    if (label.isNotBlank()) {
                        options += AskUserOption(label = label)
                    }
                }
            }
        }
        return options
    }

    private fun parseLineOptions(text: String): List<AskUserOption> {
        val trimmed = text.trim()
        if (!trimmed.startsWith("[")) {
            return trimmed
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .map { line ->
                    val separatorIndex = line.indexOf('|')
                    if (separatorIndex > 0) {
                        AskUserOption(
                            label = line.substring(0, separatorIndex).trim(),
                            description = line.substring(separatorIndex + 1).trim().takeIf { it.isNotBlank() },
                        )
                    } else {
                        AskUserOption(label = line)
                    }
                }
                .toList()
        }
        return emptyList()
    }

    /** 工具描述，注入系统提示词。 */
    fun describe(): String {
        return """
            向用户提问，并等待用户回答。适用于需要用户做选择、确认方向、补充关键信息的场景。

            何时使用：
              - 需要用户在多个方案中选择（例如「用 A 还是 B」）
              - 关键参数缺失且无法从上下文推断，必须问用户
              - 高风险操作前需要用户明确确认

            何时不用：
              - 能从上下文推断的，不要问
              - 只是打招呼或闲聊
              - 用户已经明确回答过的问题

            参数：
              question            必填，要问的问题
              options             可选，预设选项。支持 JSON 数组：
                                    [{"label":"选项A","description":"说明"},{"label":"选项B"}]
                                  也可用换行分隔，每行一个选项，用 | 分隔说明：
                                    选项A|这是说明
                                    选项B
              allow_multiple      可选，是否允许多选，默认 false
              allow_custom_input  可选，是否允许用户自己输入，默认 true
              placeholder         可选，自定义输入框的占位提示

            用户可以选择预设选项，也可以自己打字回答。答复会作为工具结果返回给你。
        """.trimIndent()
    }
}