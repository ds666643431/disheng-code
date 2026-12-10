package com.ai.assistance.operit.data.preferences

import android.content.Context
import android.content.SharedPreferences

/**
 * 效率机制开关。
 *
 * 这些机制借鉴自 MiniMax Code 与 DeepSeek Harness 的省 token 设计，
 * 每项独立可控，出问题时可单独关闭而不影响其他机制。
 */
object EfficiencyPreferences {
    private const val PREFS_NAME = "efficiency_preferences"

    private const val KEY_TOOL_RESULT_COMPACTION = "tool_result_compaction"
    private const val KEY_FAILED_ATTEMPT_FILTER = "failed_attempt_filter"
    private const val KEY_STRUCTURED_COMPACTION = "structured_compaction"
    private const val KEY_PTC_ENABLED = "ptc_enabled"

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(
                        PREFS_NAME,
                        Context.MODE_PRIVATE
                    )
                }
            }
        }
    }

    private fun requirePrefs(): SharedPreferences =
        prefs ?: error("EfficiencyPreferences not initialized; call init(context) first")

    /** 工具结果熔断：超限结果落盘，只回摘要。默认开启。 */
    var toolResultCompaction: Boolean
        get() = requirePrefs().getBoolean(KEY_TOOL_RESULT_COMPACTION, true)
        set(value) = requirePrefs().edit().putBoolean(KEY_TOOL_RESULT_COMPACTION, value).apply()

    /** 失败 attempt 过滤：空回复与失败 attempt 不进模型历史。默认开启。 */
    var failedAttemptFilter: Boolean
        get() = requirePrefs().getBoolean(KEY_FAILED_ATTEMPT_FILTER, true)
        set(value) = requirePrefs().edit().putBoolean(KEY_FAILED_ATTEMPT_FILTER, value).apply()

    /** 结构化压缩：总结时保留可复用命令与失败路径。默认开启。 */
    var structuredCompaction: Boolean
        get() = requirePrefs().getBoolean(KEY_STRUCTURED_COMPACTION, true)
        set(value) = requirePrefs().edit().putBoolean(KEY_STRUCTURED_COMPACTION, value).apply()

    /** PTC 沙盒编排：run_code 工具。默认关闭，需手动开启。 */
    var ptcEnabled: Boolean
        get() = requirePrefs().getBoolean(KEY_PTC_ENABLED, false)
        set(value) = requirePrefs().edit().putBoolean(KEY_PTC_ENABLED, value).apply()
}