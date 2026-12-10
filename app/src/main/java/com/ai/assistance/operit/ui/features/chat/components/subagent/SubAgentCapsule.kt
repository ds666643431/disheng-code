package com.ai.assistance.operit.ui.features.chat.components.subagent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.operit.core.tools.subagent.SubAgentSession
import com.ai.assistance.operit.core.tools.subagent.SubAgentSessionRegistry
import com.ai.assistance.operit.core.tools.subagent.SubAgentState
import com.ai.assistance.operit.data.model.ChatMessage
import com.ai.assistance.operit.ui.theme.isLiquidGlassSupported
import com.ai.assistance.operit.ui.theme.liquidGlass

/**
 * 子代理状态胶囊。
 *
 * 显示在聊天界面右上角，圆形胶囊 + 液态玻璃质感。
 * 运行中显示旋转指示与呼吸光点，空闲时不显示（避免常驻遮挡）。
 * 点击后展开半屏面板查看子代理的实际对话。
 */
@Composable
fun SubAgentCapsule(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val sessions by SubAgentSessionRegistry.sessions.collectAsState()
    val runningCount = sessions.count { it.state == SubAgentState.RUNNING }

    // 单次销毁：已完成的会话保留一段时间供查看，超时后自动清理。
    LaunchedEffect(sessions.any { it.state != SubAgentState.RUNNING }) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            SubAgentSessionRegistry.purgeExpired()
        }
    }

    // 只在有子代理存在时显示；全部销毁后自动消失。
    AnimatedVisibility(
        visible = sessions.isNotEmpty(),
        enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.85f),
        exit = fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.85f),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(20.dp)
        val glassEnabled = isLiquidGlassSupported()

        Surface(
            modifier =
                Modifier
                    .height(36.dp)
                    .liquidGlass(
                        enabled = glassEnabled,
                        shape = shape,
                        containerColor = MaterialTheme.colorScheme.surface,
                        shadowElevation = 12.dp,
                        borderWidth = 0.35.dp,
                        blurRadius = 22.dp,
                        overlayAlphaBoost = 0.06f,
                        enableLens = true,
                    )
                    .clip(shape)
                    .background(
                        if (glassEnabled) Color.Transparent
                        else MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                    )
                    .clickable(onClick = onClick),
            shape = shape,
            color = Color.Transparent,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (runningCount > 0) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.SmartToy,
                        contentDescription = "子代理",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text =
                        if (runningCount > 0) "子代理运行中 $runningCount"
                        else "子代理空闲 ${sessions.size}",
                    style = MaterialTheme.typography.labelMedium,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 子代理半屏面板。
 *
 * 占据主会话一半高度，液态玻璃背景，展示子代理的实际对话内容。
 * 面板本身不写入任何持久化存储，关闭后内容随会话销毁。
 */
@Composable
fun SubAgentPanel(
    modifier: Modifier = Modifier,
    onClose: () -> Unit,
) {
    val sessions by SubAgentSessionRegistry.sessions.collectAsState()
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val glassEnabled = isLiquidGlassSupported()

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .liquidGlass(
                    enabled = glassEnabled,
                    shape = shape,
                    containerColor = MaterialTheme.colorScheme.surface,
                    shadowElevation = 20.dp,
                    borderWidth = 0.4.dp,
                    blurRadius = 30.dp,
                    overlayAlphaBoost = 0.08f,
                    enableLens = true,
                )
                .clip(shape)
                .background(
                    if (glassEnabled) Color.Transparent
                    else MaterialTheme.colorScheme.surface.copy(alpha = 0.86f)
                ),
        shape = shape,
        color = Color.Transparent,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            PanelHeader(sessionCount = sessions.size, onClose = onClose)

            if (sessions.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "暂无子代理会话",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(sessions, key = { it.id }) { session ->
                        SubAgentSessionCard(session = session)
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelHeader(sessionCount: Int, onClose: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.SmartToy,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = "子代理会话",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "$sessionCount",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onClose) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "关闭",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SubAgentSessionCard(session: SubAgentSession) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StateDot(state = session.state)
            Spacer(Modifier.width(8.dp))
            Text(
                text =
                    when (session.state) {
                        SubAgentState.RUNNING -> "运行中"
                        SubAgentState.FINISHED -> "已完成"
                        SubAgentState.FAILED -> "失败"
                    },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = formatDuration(session.durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(8.dp))

        Text(
            text = session.task,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )

        if (session.messages.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            SessionMessageList(messages = session.messages)
        }

        session.conclusion?.takeIf { it.isNotBlank() }?.let { conclusion ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = "结论",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = conclusion,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        session.error?.takeIf { it.isNotBlank() }?.let { error ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun SessionMessageList(messages: List<ChatMessage>) {
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().height(220.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(messages, key = { it.timestamp }) { message ->
            val isUser = message.sender == "user"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            ) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (isUser) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isUser) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
                            )
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/** 状态圆点：运行中带呼吸动画。 */
@Composable
private fun StateDot(state: SubAgentState) {
    val baseColor =
        when (state) {
            SubAgentState.RUNNING -> MaterialTheme.colorScheme.primary
            SubAgentState.FINISHED -> MaterialTheme.colorScheme.tertiary
            SubAgentState.FAILED -> MaterialTheme.colorScheme.error
        }

    val alpha =
        if (state == SubAgentState.RUNNING) {
            val transition = rememberInfiniteTransition(label = "subagent-dot")
            val animated by
                transition.animateFloat(
                    initialValue = 0.35f,
                    targetValue = 1f,
                    animationSpec =
                        infiniteRepeatable(tween(900), RepeatMode.Reverse),
                    label = "subagent-dot-alpha",
                )
            animated
        } else {
            1f
        }

    Box(
        modifier =
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(baseColor.copy(alpha = alpha)),
    )
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes > 0) "${minutes}m ${seconds}s" else "${seconds}s"
}