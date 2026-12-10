package com.ai.assistance.operit.ui.interaction

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.ai.assistance.operit.services.ServiceLifecycleOwner
import com.ai.assistance.operit.util.AppLogger

/**
 * 交互式提问的悬浮窗。
 *
 * 结构与 PermissionRequestOverlay 一致：WindowManager + ComposeView + ServiceLifecycleOwner。
 * 弹窗铺满屏幕并接收焦点，因为需要承载文本输入框。
 */
class AskUserOverlay(private val context: Context) {
    private val TAG = "AskUserOverlay"

    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var lifecycleOwner: ServiceLifecycleOwner? = null

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(context)

    fun requestOverlayPermission() {
        if (hasOverlayPermission()) return
        runCatching {
            val intent =
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    context,
                    "请允许「显示在其他应用上层」，提问才能弹出",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.onFailure { e ->
            AppLogger.e(TAG, "Error requesting overlay permission", e)
        }
    }

    fun show(request: AskUserRequest) {
        if (overlayView != null) return

        if (!hasOverlayPermission()) {
            AppLogger.e(TAG, "Cannot show ask_user overlay without permission")
            AskUserCoordinator.submit(AskUserResult.Cancelled)
            return
        }

        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val params =
            WindowManager.LayoutParams().apply {
                width = WindowManager.LayoutParams.MATCH_PARENT
                height = WindowManager.LayoutParams.MATCH_PARENT
                type =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        WindowManager.LayoutParams.TYPE_PHONE
                    }
                // 与权限弹窗不同：提问需要文本输入，因此必须可获取焦点。
                flags =
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                format = PixelFormat.TRANSLUCENT
                gravity = Gravity.TOP or Gravity.START
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }

        overlayView =
            ComposeView(context).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    AskUserContent(
                        request = request,
                        onResult = { result ->
                            AskUserCoordinator.submit(result)
                            dismiss()
                        }
                    )
                }
            }

        lifecycleOwner =
            ServiceLifecycleOwner().apply {
                handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
                handleLifecycleEvent(Lifecycle.Event.ON_START)
                handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }

        overlayView?.apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
        }

        try {
            windowManager?.addView(overlayView, params)
            AppLogger.d(TAG, "ask_user overlay added")
        } catch (e: Exception) {
            AppLogger.e(TAG, "Error adding ask_user overlay", e)
            AskUserCoordinator.submit(AskUserResult.Cancelled)
            dismiss()
        }
    }

    fun dismiss() {
        runCatching {
            overlayView?.let { view ->
                lifecycleOwner?.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleOwner?.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                lifecycleOwner?.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
                windowManager?.removeView(view)
                overlayView = null
                lifecycleOwner = null
            }
        }.onFailure { e ->
            AppLogger.e(TAG, "Error dismissing ask_user overlay", e)
        }
        windowManager = null
    }
}

@Composable
private fun AskUserContent(request: AskUserRequest, onResult: (AskUserResult) -> Unit) {
    val scheme = lightColorScheme()

    var selected by remember { mutableStateOf(setOf<String>()) }
    var customText by remember { mutableStateOf("") }
    var useCustom by remember { mutableStateOf(request.options.isEmpty()) }

    MaterialTheme(colorScheme = scheme) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(0.92f).padding(16.dp),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "需要你确认",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(10.dp))

                    Text(
                        text = request.question,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(16.dp))

                    if (request.options.isNotEmpty()) {
                        Column(
                            modifier =
                                Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            request.options.forEach { option ->
                                val isSelected = option.label in selected
                                OptionRow(
                                    option = option,
                                    isSelected = isSelected,
                                    allowMultiple = request.allowMultiple,
                                    onClick = {
                                        if (request.allowMultiple) {
                                            selected =
                                                if (isSelected) selected - option.label
                                                else selected + option.label
                                        } else {
                                            selected = setOf(option.label)
                                        }
                                        useCustom = false
                                    }
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    if (request.allowCustomInput) {
                        OutlinedTextField(
                            value = customText,
                            onValueChange = {
                                customText = it
                                if (it.isNotBlank()) {
                                    if (!request.allowMultiple) selected = emptySet()
                                    useCustom = true
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(request.placeholder ?: "也可以直接输入你的回答") },
                            maxLines = 4
                        )
                        Spacer(Modifier.height(14.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(onClick = { onResult(AskUserResult.Cancelled) }) {
                            Text("取消")
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = {
                                when {
                                    useCustom && customText.isNotBlank() ->
                                        onResult(AskUserResult.CustomInput(customText.trim()))
                                    selected.isNotEmpty() ->
                                        onResult(AskUserResult.Selected(selected.toList()))
                                    customText.isNotBlank() ->
                                        onResult(AskUserResult.CustomInput(customText.trim()))
                                    else -> Unit
                                }
                            },
                            enabled = selected.isNotEmpty() || customText.isNotBlank()
                        ) {
                            Text("确定")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(
    option: AskUserOption,
    isSelected: Boolean,
    allowMultiple: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier =
            Modifier.fillMaxWidth()
                .border(
                    width = if (isSelected) 2.dp else 1.dp,
                    color =
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(12.dp)
                )
                .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color =
            if (isSelected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (allowMultiple) {
                Checkbox(checked = isSelected, onCheckedChange = { onClick() })
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface
                )
                option.description?.let { desc ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}