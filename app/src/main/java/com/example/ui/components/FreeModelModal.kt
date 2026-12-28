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
import com.example.data.model.FreeModelConfig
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
fun FreeModelModal(
    config: FreeModelConfig,
    activeProvider: AiProvider,
    availableModels: List<String>,
    busy: Boolean,
    statusMessage: String,
    statusIsError: Boolean,
    onSaveConfig: (FreeModelConfig) -> Unit,
    onTestListModels: (FreeModelConfig) -> Unit,
    onLaunchAsMain: (FreeModelConfig) -> Unit,
    onUseOpenRouter: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var baseUrl by remember(config.baseUrl) { mutableStateOf(config.baseUrl.ifBlank { FreeModelConfig.DEFAULT_BASE_URL }) }
    var apiKey by remember(config.apiKey) { mutableStateOf(config.apiKey) }
    var model by remember(config.model) { mutableStateOf(config.model.ifBlank { FreeModelConfig.DEFAULT_MODEL }) }
    var revealKey by remember { mutableStateOf(false) }

    fun buildCurrentConfig(): FreeModelConfig = FreeModelConfig(
        baseUrl = FreeModelConfig.normalizeBaseUrl(baseUrl),
        model = model.trim().ifBlank { FreeModelConfig.DEFAULT_MODEL },
        apiKey = apiKey.trim(),
    )

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = OcInk,
        unfocusedTextColor = OcInk,
        disabledTextColor = OcMuted,
        focusedContainerColor = OcBg,
        unfocusedContainerColor = OcBg,
        disabledContainerColor = OcSurfaceDeep,
        focusedBorderColor = OcAccent,
        unfocusedBorderColor = OcLine,
        cursorColor = OcAccent,
        focusedLabelColor = OcAccent,
        unfocusedLabelColor = OcMuted,
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .widthIn(max = 560.dp),
            shape = RoundedCornerShape(14.dp),
            color = OcSurface,
            border = BorderStroke(1.dp, OcLine),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "[ FREEMODEL.IN ]",
                        color = OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = if (activeProvider == AiProvider.FREEMODEL) "active" else "standby",
                        color = if (activeProvider == AiProvider.FREEMODEL) OcOk else OcDim,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                }

                Text(
                    text = "Connect your FreeModel.in API key (starts with fm_) using the OpenAI-compatible endpoint (${FreeModelConfig.DEFAULT_BASE_URL}). Your key is stored encrypted in Android Keystore.",
                    color = OcMuted,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("FreeModel.in API Key", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp) },
                    placeholder = { Text("fm_...", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = OcDim) },
                    singleLine = true,
                    visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                                    if (clip.isNotEmpty()) apiKey = clip
                                },
                                modifier = Modifier.testTag("freemodel_paste_key_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentPaste,
                                    contentDescription = stringResource(R.string.cd_api_key_status),
                                    tint = OcMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = { revealKey = !revealKey },
                                modifier = Modifier.testTag("freemodel_toggle_key_visibility"),
                            ) {
                                Icon(
                                    imageVector = if (revealKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = stringResource(R.string.cd_toggle_key_visibility),
                                    tint = OcMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("freemodel_api_key_input"),
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp) },
                    placeholder = { Text(FreeModelConfig.DEFAULT_BASE_URL, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = OcDim) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("freemodel_base_url_input"),
                )

                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("Model ID", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp) },
                    placeholder = { Text(FreeModelConfig.DEFAULT_MODEL, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = OcDim) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.sp),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("freemodel_model_input"),
                )

                if (availableModels.isNotEmpty()) {
                    Text(
                        text = "Available models (${availableModels.size}) — tap to select:",
                        color = OcMuted,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 120.dp)
                            .verticalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        availableModels.take(30).forEach { m ->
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
                            .testTag("freemodel_use_button"),
                    ) {
                        Text("USE AS MAIN", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onTestListModels(buildCurrentConfig()) },
                        enabled = !busy,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("freemodel_test_models_button"),
                    ) {
                        Text(if (busy) "LOADING…" else "TEST / LIST MODELS", color = OcAccent, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onSaveConfig(buildCurrentConfig()) },
                        enabled = !busy,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("freemodel_save_button"),
                    ) {
                        Text("SAVE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    }
                    if (activeProvider == AiProvider.FREEMODEL) {
                        OutlinedButton(
                            onClick = onUseOpenRouter,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("freemodel_use_openrouter_button"),
                        ) {
                            Text("USE OPENROUTER", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("freemodel_close_button"),
                    ) {
                        Text("CLOSE", color = OcMuted, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
