package com.ai.assistance.operit.ui.features.chat.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.operit.api.chat.ContextCategory
import com.ai.assistance.operit.api.chat.ContextCompositionTracker

/** 分布条配色：按类别区分，保证相邻色块可辨识。 */
@Composable
private fun categoryColor(category: ContextCategory): Color =
    when (category) {
        ContextCategory.SYSTEM_PROMPT -> MaterialTheme.colorScheme.primary
        ContextCategory.TOOL_DEFINITIONS -> MaterialTheme.colorScheme.tertiary
        ContextCategory.CONVERSATION -> MaterialTheme.colorScheme.secondary
        ContextCategory.TOOL_RESULTS -> MaterialTheme.colorScheme.error
        ContextCategory.OTHER -> MaterialTheme.colorScheme.outline
    }

private fun categoryLabel(category: ContextCategory): String =
    when (category) {
        ContextCategory.SYSTEM_PROMPT -> "系统提示词"
        ContextCategory.TOOL_DEFINITIONS -> "工具定义"
        ContextCategory.CONVERSATION -> "会话历史"
        ContextCategory.TOOL_RESULTS -> "工具结果"
        ContextCategory.OTHER -> "其他"
    }

/**
 * 上下文统计触发器：液态玻璃圆环。
 *
 * 占据 header 右侧固定 32dp 位置。点击展开 [ContextStatsPanel]。
 */
@Composable
fun ContextStatsTrigger(
    usagePercentage: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = (usagePercentage / 100f).coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(targetValue = progress, label = "contextProgress")
    val progressColor =
        when {
            usagePercentage > 90 -> MaterialTheme.colorScheme.error
            usagePercentage > 75 -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        }

    val shape = CircleShape
    val glassEnabled = com.ai.assistance.operit.ui.theme.isLiquidGlassSupported()

    Box(
        modifier =
            modifier
                .size(32.dp)
                .com.ai.assistance.operit.ui.theme.liquidGlass(
                    enabled = glassEnabled,
                    shape = shape,
                    containerColor = MaterialTheme.colorScheme.surface,
                    shadowElevation = 8.dp,
                    borderWidth = 0.3.dp,
                    blurRadius = 18.dp,
                    overlayAlphaBoost = 0.04f,
                    enableLens = false,
                )
                .clip(shape)
                .background(
                    if (glassEnabled) Color.Transparent
                    else MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
                )
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = animatedProgress,
            modifier = Modifier.fillMaxWidth().padding(3.dp),
            color = progressColor,
            strokeWidth = 3.dp,
            trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        )
        Text(
            text = "${usagePercentage.toInt()}",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = progressColor,
        )
    }
}

/**
 * 上下文统计面板。
 *
 * 液态玻璃 + 圆角，内容包含：
 * - 上下文占用率与输入/输出/总量
 * - 横向分布条：系统提示词 / 工具定义 / 会话历史 / 工具结果 / 其他
 * - 缓存命中率
 * - 主动触发压缩的按钮
 */
@Composable
fun ContextStatsPanel(
    modifier: Modifier = Modifier,
    currentWindowSize: Long,
    maxWindowSize: Long,
    inputTokens: Long,
    outputTokens: Long,
    isSummarizing: Boolean,
    onSummarize: () -> Unit,
    onDismiss: () -> Unit,
) {
    val composition by ContextCompositionTracker.composition.collectAsState()
    val cacheStats by ContextCompositionTracker.cacheStats.collectAsState()

    val shape = RoundedCornerShape(20.dp)
    val glassEnabled = com.ai.assistance.operit.ui.theme.isLiquidGlassSupported()

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .com.ai.assistance.operit.ui.theme.liquidGlass(
                    enabled = glassEnabled,
                    shape = shape,
                    containerColor = MaterialTheme.colorScheme.surface,
                    shadowElevation = 18.dp,
                    borderWidth = 0.4.dp,
                    blurRadius = 28.dp,
                    overlayAlphaBoost = 0.08f,
                    enableLens = true,
                )
                .clip(shape)
                .background(
                    if (glassEnabled) Color.Transparent
                    else MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                ),
        shape = shape,
        color = Color.Transparent,
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "上下文统计",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Spacer(Modifier.height(14.dp))

            // 三个核心数字
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                StatCell(label = "上下文", value = currentWindowSize.toString())
                StatCell(label = "输入", value = inputTokens.toString())
                StatCell(label = "输出", value = outputTokens.toString())
            }

            Spacer(Modifier.height(16.dp))

            // 分布条
            Text(
                text = "上下文构成",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))

            if (composition.total > 0L) {
                CompositionBar()
                Spacer(Modifier.height(10.dp))
                CompositionLegend()
            } else {
                Text(
                    text = "发送一次消息后显示分布",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(16.dp))

            // 缓存命中率
            CacheHitRow(hitRate = cacheStats.cumulativeHitRate)

            Spacer(Modifier.height(16.dp))

            // 主动压缩按钮
            Button(
                onClick = onSummarize,
                enabled = !isSummarizing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isSummarizing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("压缩中…")
                } else {
                    Text("立即压缩上下文")
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = "压缩较早的对话，最新 40% 保持原文。",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 横向分布条：各段宽度按占比分配，总宽铺满。 */
@Composable
private fun CompositionBar() {
    val composition by ContextCompositionTracker.composition.collectAsState()
    val categories = ContextCategory.values()

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
    ) {
        categories.forEach { category ->
            val ratio = composition.ratioOf(category)
            if (ratio > 0f) {
                Box(
                    modifier =
                        Modifier
                            .weight(ratio)
                            .fillMaxWidth()
                            .background(categoryColor(category))
                )
            }
        }
    }
}

@Composable
private fun CompositionLegend() {
    val composition by ContextCompositionTracker.composition.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        ContextCategory.values().forEach { category ->
            val tokens = composition.of(category)
            if (tokens <= 0L) return@forEach
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier =
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(categoryColor(category))
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = categoryLabel(category),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${(composition.ratioOf(category) * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "≈$tokens",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CacheHitRow(hitRate: Float) {
    val percent = (hitRate * 100).toInt()
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "缓存命中率",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color =
                    if (percent > 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (percent == 0) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "中转站通常不支持 prompt cache，此项为 0 属正常。",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}