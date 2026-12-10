package com.ai.assistance.operit.ui.interaction

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ai.assistance.operit.util.AppLogger
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 交互式提问。
 *
 * 模型调用 ask_user 工具后，界面弹出选项，用户可以点选预设选项，也可以自己输入文本。
 * 机制沿用了 ToolPermissionSystem 的「工具调用 → 弹 UI → 挂起等待 → 超时兜底」思路，
 * 但载荷是通用的提问结构而非权限确认。
 */

/** 单个选项。 */
data class AskUserOption(
    val label: String,
    val description: String? = null,
)

/** 一次提问请求。 */
data class AskUserRequest(
    val id: String,
    val question: String,
    val options: List<AskUserOption>,
    val allowMultiple: Boolean,
    val allowCustomInput: Boolean,
    val placeholder: String? = null,
)

/** 用户答复。 */
sealed class AskUserResult {
    /** 用户点了选项。 */
    data class Selected(val labels: List<String>) : AskUserResult()

    /** 用户自定义输入。 */
    data class CustomInput(val text: String) : AskUserResult()

    /** 用户取消。 */
    data object Cancelled : AskUserResult()

    /** 超时未响应。 */
    data object TimedOut : AskUserResult()

    fun toModelText(): String =
        when (this) {
            is Selected ->
                if (labels.isEmpty()) {
                    "用户未选择任何选项。"
                } else {
                    labels.joinToString(prefix = "用户选择了：", separator = "、")
                }
            is CustomInput -> "用户直接回答了：$text"
            Cancelled -> "用户取消了本次提问，请不要再重复追问同一问题。"
            TimedOut -> "用户未在规定时间内响应本次提问。请基于已有信息继续，或换一种方式推进。"
        }
}

/**
 * 提问协调器。
 *
 * UI 侧订阅 [pendingRequest]，渲染后调用 [submit] 回填结果；
 * 工具侧调用 [awaitAnswer] 挂起等待。
 */
object AskUserCoordinator {
    private const val TAG = "AskUserCoordinator"

    /** 等待用户答复的最长时间。 */
    private const val TIMEOUT_MS = 5 * 60 * 1000L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _pendingRequest = MutableStateFlow<AskUserRequest?>(null)
    val pendingRequest = _pendingRequest.asStateFlow()

    private var currentCallback: ((AskUserResult) -> Unit)? = null

    /** 当前悬挂的悬浮窗实例，answer 或超时后必须销毁。 */
    private var activeOverlay: AskUserOverlay? = null

    /**
     * 发起提问并挂起等待答复。
     *
     * 必须在协程中调用。[timeoutMs] 为 null 时使用默认超时。
     */
    suspend fun awaitAnswer(
        context: Context,
        question: String,
        options: List<AskUserOption>,
        allowMultiple: Boolean,
        allowCustomInput: Boolean,
        placeholder: String?,
        timeoutMs: Long? = null,
    ): AskUserResult {
        val request =
            AskUserRequest(
                id = UUID.randomUUID().toString(),
                question = question,
                options = options,
                allowMultiple = allowMultiple,
                allowCustomInput = allowCustomInput,
                placeholder = placeholder,
            )

        return withTimeoutOrNull(timeoutMs ?: TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                currentCallback = { result ->
                    AppLogger.d(TAG, "ask_user answered: ${result.javaClass.simpleName}")
                    currentCallback = null
                    mainHandler.post {
                        activeOverlay?.dismiss()
                        activeOverlay = null
                        _pendingRequest.value = null
                    }
                    if (continuation.isActive) {
                        continuation.resume(result)
                    }
                }

                continuation.invokeOnCancellation {
                    currentCallback = null
                    mainHandler.post {
                        activeOverlay?.dismiss()
                        activeOverlay = null
                        _pendingRequest.value = null
                    }
                }

                // 实际弹出悬浮窗。缺悬浮窗权限时先引导授权，本次按取消处理，
                // 避免工具一直挂起直到超时。
                mainHandler.post {
                    AppLogger.d(TAG, "ask_user displayed: ${request.id}")
                    val overlay = AskUserOverlay(context)
                    if (!overlay.hasOverlayPermission()) {
                        overlay.requestOverlayPermission()
                        currentCallback = null
                        _pendingRequest.value = null
                        if (continuation.isActive) {
                            continuation.resume(AskUserResult.Cancelled)
                        }
                        return@post
                    }
                    activeOverlay = overlay
                    _pendingRequest.value = request
                    overlay.show(request)
                }
            }
        } ?: AskUserResult.TimedOut.also {
            AppLogger.d(TAG, "ask_user timed out")
            currentCallback = null
            mainHandler.post {
                activeOverlay?.dismiss()
                activeOverlay = null
                _pendingRequest.value = null
            }
        }
    }

    /**
     * UI 侧回填答复。
     */
    fun submit(result: AskUserResult) {
        val callback = currentCallback
        currentCallback = null
        mainHandler.post {
            activeOverlay?.dismiss()
            activeOverlay = null
            _pendingRequest.value = null
        }
        callback?.invoke(result)
    }

    /** 当前是否有未处理的提问。 */
    fun hasPending(): Boolean = _pendingRequest.value != null
}