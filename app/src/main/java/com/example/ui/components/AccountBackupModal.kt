package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.ChatEntity
import com.example.ui.CloudSyncStatus
import com.example.ui.CloudUiState
import com.example.ui.auth.GoogleSignInButton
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
import com.example.ui.theme.OcWarn
import com.google.firebase.auth.FirebaseUser

@Composable
fun AccountBackupModal(
    currentUser: FirebaseUser?,
    localChatCount: Int,
    cloudChatsState: CloudUiState<List<ChatEntity>>?,
    syncStatus: CloudSyncStatus,
    backupFeedback: String,
    backupFeedbackIsError: Boolean,
    onAuthSuccess: () -> Unit,
    onSyncNow: () -> Unit,
    onRestoreFromCloud: () -> Unit,
    onSignOut: () -> Unit,
    onExportJsonBackup: (includeSecrets: Boolean) -> Unit,
    onImportJsonBackup: () -> Unit,
    onDismiss: () -> Unit,
    onBeforeSignInLaunch: () -> Unit = {},
) {
    var authStatusMsg by remember { mutableStateOf("") }
    var authStatusIsError by remember { mutableStateOf(false) }
    var includeSecretsInExport by remember { mutableStateOf(false) }
    var isSigningOut by remember(currentUser?.uid) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(currentUser?.uid) {
        if (currentUser != null) {
            authStatusMsg = ""
            authStatusIsError = false
        }
    }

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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "[ ACCOUNT & DATA BACKUP ]",
                        color = OcAccent,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "$localChatCount local chats",
                        color = OcDim,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                }

                // Section 1: Google Sign-In & Cloud Firestore Sync
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(OcSurfaceDeep)
                        .border(1.dp, OcLine, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "GOOGLE CLOUD SYNC",
                        color = OcInk,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                    )

                    if (currentUser == null) {
                        Text(
                            text = "Sign in with Google to automatically back up and restore your conversations and app settings across updates or reinstalls.",
                            color = OcMuted,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                        GoogleSignInButton(
                            onAuthStart = {
                                authStatusMsg = ""
                                authStatusIsError = false
                            },
                            onBeforeLaunch = onBeforeSignInLaunch,
                            onAuthSuccess = {
                                authStatusMsg = "Signed in. Syncing conversations…"
                                authStatusIsError = false
                                onAuthSuccess()
                            },
                            onAuthError = { msg ->
                                authStatusMsg = msg
                                authStatusIsError = true
                            },
                            onAuthCancelled = {
                                authStatusMsg = "Sign-in was cancelled. Tap above to try again."
                                authStatusIsError = false
                            },
                        )
                        if (authStatusMsg.isNotEmpty()) {
                            Text(
                                text = authStatusMsg,
                                color = if (authStatusIsError) OcError else OcWarn,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                            )
                        }
                    } else {
                        val userLabel = currentUser.displayName?.takeIf { it.isNotBlank() }
                            ?: currentUser.email
                            ?: "Google User"
                        val emailLabel = currentUser.email.orEmpty()
                        val cloudBadge = when (cloudChatsState) {
                            is CloudUiState.Loading, null -> "Connecting to cloud…"
                            is CloudUiState.Success -> "${cloudChatsState.data.size} cloud chat(s) linked"
                            is CloudUiState.Error -> "Cloud error: ${cloudChatsState.message}"
                        }
                        val cloudBadgeColor = when (cloudChatsState) {
                            is CloudUiState.Error -> OcError
                            is CloudUiState.Success -> OcOk
                            else -> OcMuted
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = userLabel,
                                    color = OcOk,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (emailLabel.isNotBlank() && emailLabel != userLabel) {
                                    Text(
                                        text = emailLabel,
                                        color = OcMuted,
                                        fontFamily = JetBrainsMonoFamily,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .border(1.dp, OcOk.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "SIGNED IN",
                                    color = OcOk,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        Text(
                            text = cloudBadge,
                            color = cloudBadgeColor,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                        )

                        if (syncStatus.lastSyncMessage.isNotEmpty()) {
                            Text(
                                text = syncStatus.lastSyncMessage,
                                color = if (syncStatus.isError) OcError else OcMuted,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onSyncNow,
                                enabled = !syncStatus.isSyncing,
                                colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("cloud_sync_now_button"),
                            ) {
                                Text(
                                    text = if (syncStatus.isSyncing) "SYNCING…" else "SYNC NOW",
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                )
                            }
                            OutlinedButton(
                                onClick = onRestoreFromCloud,
                                enabled = !syncStatus.isSyncing,
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("cloud_restore_button"),
                            ) {
                                Text(
                                    text = "RESTORE",
                                    color = OcInk,
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 11.sp,
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                if (!isSigningOut) {
                                    isSigningOut = true
                                    onSignOut()
                                }
                            },
                            enabled = !isSigningOut,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("google_sign_out_button"),
                        ) {
                            Text(
                                text = if (isSigningOut) "SIGNING OUT…" else "SIGN OUT",
                                color = OcError,
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }

                // Section 2: Offline File Export & Import (.json)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(OcSurfaceDeep)
                        .border(1.dp, OcLine, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "FILE BACKUP (EXPORT & IMPORT .JSON)",
                        color = OcInk,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                    )
                    Text(
                        text = "Export all conversations and app preferences to a portable .json file in Google Files / Downloads, or import an existing backup file anytime—even without signing in.",
                        color = OcMuted,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { includeSecretsInExport = !includeSecretsInExport }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = includeSecretsInExport,
                            onCheckedChange = { includeSecretsInExport = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = OcAccent,
                                uncheckedColor = OcMuted,
                                checkmarkColor = OcBg,
                            ),
                            modifier = Modifier.testTag("backup_include_secrets_checkbox"),
                        )
                        Text(
                            text = "Include API keys & tokens in exported file (store file privately)",
                            color = OcMuted,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onExportJsonBackup(includeSecretsInExport) },
                            colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("export_backup_button"),
                        ) {
                            Text(
                                text = "EXPORT DATA",
                                fontFamily = JetBrainsMonoFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                            )
                        }
                        OutlinedButton(
                            onClick = onImportJsonBackup,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("import_backup_button"),
                        ) {
                            Text(
                                text = "IMPORT DATA",
                                color = OcInk,
                                fontFamily = JetBrainsMonoFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                            )
                        }
                    }

                    if (backupFeedback.isNotEmpty()) {
                        Text(
                            text = backupFeedback,
                            color = if (backupFeedbackIsError) OcError else OcOk,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("backup_modal_close_button"),
                ) {
                    Text("CLOSE", color = OcInk, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                }
            }
        }
    }
}
