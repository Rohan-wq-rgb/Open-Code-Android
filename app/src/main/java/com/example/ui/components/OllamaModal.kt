package com.example.ui.components

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.AiProvider
import com.example.data.model.OllamaConfig
import com.example.data.model.OllamaMode
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcBg
import com.example.ui.theme.OcDim
import com.example.ui.theme.OcError
import com.example.ui.theme.OcInk
import com.example.ui.theme.OcLine
import com.example.ui.theme.OcMuted
import com.example.ui.theme.OcOk
import com.example.ui.theme.OcSurface
import com.example.ui.theme.OcSurfaceDeep

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OllamaModal(
    config: OllamaConfig,
    activeProvider: AiProvider,
    availableModels: List<String>,
    busy: Boolean,
    statusMessage: String,
    statusIsError: Boolean,
    onSaveConfig: (OllamaConfig) -> Unit,
    onTestListModels: (OllamaConfig) -> Unit,
    onLaunchAsMain: (OllamaConfig) -> Unit,
    onUseOpenRouter: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var mode by remember(config.mode) { mutableStateOf(config.mode) }
    var hostUrl by remember(config.hostUrl, config.mode) {
        mutableStateOf(
            if (config.mode == OllamaMode.CLOUD) OllamaConfig.DEFAULT_CLOUD_HOST
            else config.hostUrl.ifBlank { OllamaConfig.DEFAULT_CUSTOM_HOST }
        )
    }
    var apiKey by remember(config.apiKey) { mutableStateOf(config.apiKey) }
    var model by remember(config.model) { mutableStateOf(config.model.ifBlank { OllamaConfig.DEFAULT_MODEL }) }
    var revealKey by remember { mutableStateOf(false) }

    fun buildCurrentConfig(): OllamaConfig {
        val cleanHost = if (mode == OllamaMode.CLOUD) {
            OllamaConfig.DEFAULT_CLOUD_HOST
        } else {
            OllamaConfig.normalizeHost(hostUrl.ifBlank { OllamaConfig.DEFAULT_CUSTOM_HOST })
        }
        return OllamaConfig(
            mode = mode,
            hostUrl = cleanHost,
            model = model.trim().ifBlank { OllamaConfig.DEFAULT_MODEL },
            apiKey = apiKey.trim(),
        )
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = OcInk,
        unfocusedTextColor = OcInk,
        disabledTextColor = OcMuted,
        focusedContainerColor = OcBg,
        unfocusedContainerColor = OcBg,
        disabledContainerColor = OcSurfaceDeep,
        focusedBorderColor = OcAccent,
        unfocusedBorderColor = OcLine,
        disabledBorderColor = OcLine,
        cursorColor = OcAccent,
        focusedPlaceholderColor = OcDim,
        unfocusedPlaceholderColor = OcDim,
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .widthIn(max = 640.dp),
            shape = RoundedCornerShape(10.dp),
            color = OcSurface,
            border = BorderStroke(1.dp, OcLine),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "[ OLLAMA ]",
                        color = OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = if (activeProvider == AiProvider.OLLAMA) "active" else "standby",
                        color = if (activeProvider == AiProvider.OLLAMA) OcOk else OcDim,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp,
                    )
                }

                Text(
                    text = "Connect to Ollama Cloud (https://ollama.com) or your custom Ollama server URL. Launch any model as the main coding assistant or run commands in /term (pkg install ollama).",
                    color = OcMuted,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )

                // Mode selector
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OllamaMode.entries.forEach { m ->
                        val selected = mode == m
                        Surface(
                            onClick = {
                                mode = m
                                hostUrl = if (m == OllamaMode.CLOUD) {
                                    OllamaConfig.DEFAULT_CLOUD_HOST
                                } else {
                                    hostUrl.takeIf { it != OllamaConfig.DEFAULT_CLOUD_HOST && it.isNotBlank() }
                                        ?: OllamaConfig.DEFAULT_CUSTOM_HOST
                                }
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = if (selected) OcAccent.copy(alpha = 0.18f) else OcBg,
                            border = BorderStroke(1.dp, if (selected) OcAccent else OcLine),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("ollama_mode_${m.name.lowercase()}"),
                        ) {
                            Text(
                                text = m.label,
                                color = if (selected) OcAccent else OcInk,
                                fontFamily = JetBrainsMonoFamily,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                // Endpoint URL
                Text(
                    text = "ENDPOINT URL",
                    color = OcDim,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    letterSpacing = 1.2.sp,
                )
                OutlinedTextField(
                    value = if (mode == OllamaMode.CLOUD) OllamaConfig.DEFAULT_CLOUD_HOST else hostUrl,
                    onValueChange = { if (mode == OllamaMode.CUSTOM) hostUrl = it },
                    enabled = mode == OllamaMode.CUSTOM,
                    placeholder = {
                        Text("http://10.0.2.2:11434 or https://your-host", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ollama_host_input"),
                )

                // API key
                Text(
                    text = if (mode == OllamaMode.CLOUD) "OLLAMA CLOUD API KEY (ENCRYPTED)" else "API KEY (OPTIONAL FOR CUSTOM SERVER)",
                    color = OcDim,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    letterSpacing = 1.2.sp,
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    placeholder = {
                        Text(
                            if (mode == OllamaMode.CLOUD) "Paste key from ollama.com/settings/keys" else "Optional bearer token",
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ollama_api_key_input"),
                    trailingIcon = {
                        Row {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                                    if (clip.isNotEmpty()) apiKey = clip
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentPaste,
                                    contentDescription = "Paste API key from clipboard",
                                    tint = OcMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            IconButton(onClick = { revealKey = !revealKey }) {
                                Icon(
                                    imageVector = if (revealKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = stringResource(R.string.cd_toggle_key_visibility),
                                    tint = OcMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                )

                // Model name
                Text(
                    text = "MODEL",
                    color = OcDim,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    letterSpacing = 1.2.sp,
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    placeholder = {
                        Text(OllamaConfig.DEFAULT_MODEL, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ollama_model_input"),
                )

                if (availableModels.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 120.dp)
                            .verticalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        availableModels.take(24).forEach { m ->
                            val isSel = m == model.trim()
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSel) OcAccent.copy(alpha = 0.2f) else OcBg)
                                    .border(1.dp, if (isSel) OcAccent else OcLine, RoundedCornerShape(6.dp))
                                    .clickable { model = m }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = m,
                                    color = if (isSel) OcAccent else OcInk,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }

                if (statusMessage.isNotBlank()) {
                    Text(
                        text = statusMessage,
                        color = if (statusIsError) OcError else OcOk,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }

                // Actions
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onLaunchAsMain(buildCurrentConfig()) },
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("ollama_launch_button"),
                    ) {
                        Text("LAUNCH AS MAIN", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onTestListModels(buildCurrentConfig()) },
                        enabled = !busy,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("ollama_test_models_button"),
                    ) {
                        Text(if (busy) "LOADING…" else "TEST / LIST MODELS", color = OcAccent, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onSaveConfig(buildCurrentConfig()) },
                        enabled = !busy,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("ollama_save_button"),
                    ) {
                        Text("SAVE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    }
                    if (activeProvider == AiProvider.OLLAMA) {
                        OutlinedButton(
                            onClick = onUseOpenRouter,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("ollama_use_openrouter_button"),
                        ) {
                            Text("USE OPENROUTER", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("ollama_close_button"),
                    ) {
                        Text("CLOSE", color = OcMuted, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
