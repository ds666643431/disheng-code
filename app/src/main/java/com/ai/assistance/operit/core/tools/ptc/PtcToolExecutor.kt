package com.ai.assistance.operit.core.tools.ptc

import android.content.Context
import com.ai.assistance.operit.core.tools.StringResultData
import com.ai.assistance.operit.core.tools.ToolExecutor
import com.ai.assistance.operit.core.tools.javascript.JsEngine
import com.ai.assistance.operit.data.model.AITool
import com.ai.assistance.operit.data.model.ToolResult
import com.ai.assistance.operit.data.model.ToolValidationResult
import com.ai.assistance.operit.util.AppLogger
import org.json.JSONObject

/**
 * PTC（Programmatic Tool Orchestration，程序化工具编排）执行器。
 *
 * 借鉴 MiniMax Code 的 run_code 设计：模型不再每轮单次调用一个工具，而是在 QuickJS 沙盒中
 * 编写一段 JavaScript，一次性编排多个工具调用，在沙盒内完成大输出过滤与结构化聚合，
 * 只把精简结论带回模型上下文。
 *
 * 与逐个调用工具相比，中间结果不进入历史，多步任务的上下文增长从线性降为常数。
 *
 * 实现复用现有 JS 运行时：沙盒内的 Tools 对象（JsTools.kt）已封装 read / grep / list 等
 * 便捷方法，底层走 toolCall 桥，因此本执行器只需包装执行与结果收敛。
 */
class PtcToolExecutor(private val context: Context) : ToolExecutor {

    companion object {
        private const val TAG = "PtcToolExecutor"
        const val TOOL_NAME = "run_code"

        /** 单次编排的最长执行时间。 */
        private const val TIMEOUT_SECONDS = 60L

        /**
         * 脚本返回值的长度上限。
         *
         * 这是 PTC 的兜底闸门：理想情况下模型应在脚本内自行过滤，只 return 精简结论；
         * 超限时由此处截断并提示模型在脚本内收敛。
         */
        private const val MAX_RETURN_CHARS = 16 * 1024
    }

    override fun invoke(tool: AITool): ToolResult {
        val code = tool.parameters.find { it.name == "code" }?.value
        if (code.isNullOrBlank()) {
            return ToolResult(
                toolName = TOOL_NAME,
                success = false,
                result = StringResultData(""),
                error = "run_code requires a non-empty 'code' parameter"
            )
        }

        return try {
            val engine = JsEngine(context)
            val rawResult =
                engine.executeScriptCode(
                    script = wrapScript(code),
                    timeoutSec = TIMEOUT_SECONDS
                )

            val output = normalizeResult(rawResult)
            if (output.isBlank()) {
                return ToolResult(
                    toolName = TOOL_NAME,
                    success = false,
                    result = StringResultData(""),
                    error = "run_code returned no value; the script must return the conclusion"
                )
            }

            ToolResult(
                toolName = TOOL_NAME,
                success = true,
                result = StringResultData(buildResultPayload(output))
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "run_code execution failed: ${e.message}", e)
            ToolResult(
                toolName = TOOL_NAME,
                success = false,
                result = StringResultData(""),
                error = "run_code failed: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    override fun validateParameters(tool: AITool): ToolValidationResult {
        val code = tool.parameters.find { it.name == "code" }?.value
        return if (code.isNullOrBlank()) {
            ToolValidationResult(valid = false, errorMessage = "Missing required parameter: code")
        } else {
            ToolValidationResult(valid = true)
        }
    }

    /**
     * 包装模型脚本。
     *
     * 沙盒内已存在 Tools 对象与 toolCall 桥，这里只声明约定：脚本体本身就是一段可以直接
     * 使用 await 的代码，末尾的返回值作为结论回传。
     */
    private fun wrapScript(code: String): String {
        return """
            var __ptcConclusion = await (async function() {
            $code
            })();
            if (__ptcConclusion === undefined || __ptcConclusion === null) {
                return "";
            }
            if (typeof __ptcConclusion === "string") {
                return __ptcConclusion;
            }
            try {
                return JSON.stringify(__ptcConclusion);
            } catch (_error) {
                return String(__ptcConclusion);
            }
        """.trimIndent()
    }

    /** 把引擎返回值收敛成字符串。 */
    private fun normalizeResult(raw: Any?): String {
        return when (raw) {
            null -> ""
            is String -> unwrapEnginePayload(raw)
            else -> raw.toString()
        }
    }

    /**
     * 引擎成功时返回的是 JSON 载荷字符串，失败时是错误载荷。
     *
     * 这里只取 success 分支的 data；错误交由调用方按 success 标记处理。
     */
    private fun unwrapEnginePayload(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) {
            return raw
        }
        return try {
            val json = JSONObject(trimmed)
            if (json.optBoolean("success", false)) {
                val data = json.opt("data")
                when {
                    data == null || data == JSONObject.NULL -> raw
                    data is String -> data
                    else -> data.toString()
                }
            } else {
                val message = json.optString("message").ifBlank { "run_code execution failed" }
                throw IllegalStateException(message)
            }
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            raw
        }
    }

    /** 超限时截断并提示模型在脚本内收敛结果。 */
    private fun buildResultPayload(output: String): String {
        if (output.length <= MAX_RETURN_CHARS) {
            return output
        }
        return buildString {
            appendLine("[run_code 返回值过大已截断] 原始 ${output.length} 字符，保留前 $MAX_RETURN_CHARS 字符。")
            appendLine("应在脚本内过滤并只 return 结论，不要把大段原始内容返回给模型。")
            appendLine()
            append(output.take(MAX_RETURN_CHARS))
        }
    }

    /** 工具描述：引导模型在多步工具任务中优先使用 run_code。 */
    fun describe(): String {
        return """
            在沙盒中执行一段 JavaScript，一次性编排多个工具调用，只把最终结论返回上下文。

            何时使用：需要连续执行 2 个以上工具，且中间结果不需要全部进入上下文时。
            例如「读多个文件后统计匹配数」「grep 后再读取命中位置」「抓取多个网页后汇总」。

            何时不用：只需要单个工具、且结果本身很小；或后续步骤依赖前一步的完整输出。

            沙盒内可用：
              Tools.Files.read(path) / readPart(path, startLine, endLine) / list(path)
              Tools.Files.exists(path) / write(path, content)
              toolCall(toolName, params) —— 任意已注册工具
              await 可用，可并发 Promise.all([...])

            要求：脚本必须 return 你需要的结论（字符串或可 JSON 序列化的对象）。
            禁止：把大段原始内容直接 return；中间结果应在脚本内过滤掉。

            参数：
              code        必填，JavaScript 源码（顶层可用 await，末尾 return 结论）
              description 可选，一句话说明这段脚本做什么
        """.trimIndent()
    }
}