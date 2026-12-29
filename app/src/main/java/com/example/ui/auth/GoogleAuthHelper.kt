package com.example.ui.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcAccent
import com.example.ui.theme.OcBg
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Unwraps Compose Dialog / ContextThemeWrapper chains to locate the hosting Activity
 * required by Jetpack Credential Manager.
 */
internal tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun classifyAuthErrorMessage(error: Throwable): String {
    if (error is FirebaseAuthException) {
        return when (error.errorCode) {
            "ERROR_OPERATION_NOT_ALLOWED" ->
                "Google Sign-In is disabled in Firebase Authentication settings. Use JSON Backup below instead."
            "ERROR_INVALID_CREDENTIAL", "ERROR_INVALID_USER_TOKEN", "ERROR_USER_TOKEN_EXPIRED" ->
                "Google sign-in token expired or was invalid. Tap Sign in with Google again."
            "ERROR_USER_DISABLED" ->
                "This Google account has been disabled in Firebase Authentication."
            "ERROR_NETWORK_REQUEST_FAILED" ->
                "Network error contacting Firebase Auth. Check your connection and retry."
            "ERROR_TOO_MANY_REQUESTS" ->
                "Too many sign-in attempts. Wait a moment and try again."
            else -> "Firebase Auth error (${error.errorCode}): ${error.localizedMessage ?: "sign-in failed"}"
        }
    }
    if (error is GoogleIdTokenParsingException) {
        return "Received an unreadable Google ID token. Update Google Play Services and try again."
    }
    val raw = error.localizedMessage ?: error.message ?: "Google Sign-In failed"
    val lower = raw.lowercase()
    return when {
        error is GetCredentialUnsupportedException ->
            "Google Sign-In is not supported on this device/emulator image. Use JSON Backup & Import below instead."
        error is GetCredentialProviderConfigurationException ->
            "Google Play Services Sign-In provider is missing or outdated on this device. Update Play Services or use JSON Backup below."
        error is NoCredentialException ->
            "No Google account found on this device. Add a Google account in device Settings, or use JSON Backup below."
        "developer_error" in lower || "10:" in lower || "12500" in lower ->
            "Google Sign-In certificate/SHA-1 mismatch for this APK build. Verify the registered keystore or use JSON Backup below."
        "16:" in lower || "cannot find a matching credential" in lower ->
            "Google account selection failed (error 16). Make sure a Google account is signed into the device and Play Services is up to date."
        "network" in lower || "timeout" in lower || "unable to resolve" in lower ->
            "Network error while contacting Google Sign-In. Check your connection and try again."
        "28444" in lower || "reauth" in lower ->
            "Google Sign-In could not verify app identity (error 28444). Check Play Services & SHA-1 config, or use JSON Backup."
        error is GetCredentialException ->
            "Google Sign-In failed (${error.type.substringAfterLast('.')}): $raw"
        else -> raw
    }
}

fun attemptAutoSignIn(
    context: Context,
    credentialManager: CredentialManager?,
    onAuthSuccess: () -> Unit,
    onUnauthenticated: () -> Unit,
    scope: CoroutineScope,
): kotlinx.coroutines.Job? {
    val cm = credentialManager ?: run {
        onUnauthenticated()
        return null
    }
    val auth = try {
        Firebase.auth
    } catch (e: Exception) {
        Log.w("Auth", "FirebaseAuth unavailable during auto sign-in: ${e.message}")
        onUnauthenticated()
        return null
    }
    if (auth.currentUser != null) {
        onAuthSuccess()
        return null
    }
    val activity = context.findActivity() ?: run {
        onUnauthenticated()
        return null
    }
    val clientId = resolveDefaultWebClientId(activity) ?: run {
        onUnauthenticated()
        return null
    }

    val googleIdOption = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(true)
        .setServerClientId(clientId)
        .setAutoSelectEnabled(true)
        .build()

    // One credential option per GetCredentialRequest keeps API 36 responsive
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(googleIdOption)
        .build()

    return scope.launch {
        try {
            val result = cm.getCredential(activity, request)
            val cred = result.credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                onAuthSuccess()
            } else {
                onUnauthenticated()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("Auth", "Silent auto sign-in skipped: ${e.javaClass.simpleName}: ${e.message}")
            onUnauthenticated()
        }
    }
}

fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager?,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope,
    onAuthCancelled: () -> Unit = {},
    onBeforeLaunch: () -> Unit = {},
) {
    val cm = credentialManager ?: run {
        onAuthError("Google Sign-In is unavailable on this device (Credential Manager missing). Use JSON Export/Import below.")
        return
    }
    val clientId = resolveDefaultWebClientId(context)
    if (clientId == null) {
        onAuthError("Google Sign-In configuration missing: default_web_client_id not found. Use JSON Export/Import below.")
        return
    }

    val activity = context.findActivity() ?: run {
        onAuthError("Unable to launch Google Sign-In without an active screen context.")
        return
    }

    val auth = try {
        Firebase.auth
    } catch (e: Exception) {
        Log.e("Auth", "FirebaseAuth unavailable", e)
        onAuthError("Firebase Authentication failed to initialize: ${e.localizedMessage ?: "unknown error"}")
        return
    }

    // Cancel any in-flight cold-start silent sign-in so two CredentialManager requests never collide
    onBeforeLaunch()

    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    // One credential option per GetCredentialRequest keeps API 36 bottom sheet responsive
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(signInOption)
        .build()

    scope.launch {
        try {
            val result = cm.getCredential(activity, request)
            val cred = result.credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                onAuthSuccess()
            } else {
                onAuthError("Unexpected credential type returned (${cred.type}).")
            }
        } catch (e: GetCredentialCancellationException) {
            Log.w("Auth", "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
            onAuthCancelled()
        } catch (e: CancellationException) {
            // Re-throw so LeftCompositionCancellationException on unmount never logs as failure
            throw e
        } catch (e: Exception) {
            Log.e("Auth", "Google Sign-In failed", e)
            onAuthError(classifyAuthErrorMessage(e))
        }
    }
}

fun signOutWithCleanup(
    credentialManager: CredentialManager?,
    scope: CoroutineScope,
    onPreSignOutCleanup: suspend () -> Unit = {},
    onSignOutComplete: () -> Unit = {},
) {
    scope.launch {
        withContext(NonCancellable) {
            try {
                onPreSignOutCleanup()
            } catch (e: Exception) {
                Log.w("Auth", "Pre-sign-out cleanup warning: ${e.message}")
            }
            try {
                credentialManager?.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w("Auth", "Failed to clear credential state: ${e.message}")
            } finally {
                try {
                    Firebase.auth.signOut()
                } catch (e: Exception) {
                    Log.w("Auth", "Firebase signOut warning: ${e.message}")
                }
                onSignOutComplete()
            }
        }
    }
}

@Composable
fun GoogleSignInButton(
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    onAuthCancelled: () -> Unit = {},
    onAuthStart: () -> Unit = {},
    onBeforeLaunch: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) {
        runCatching { CredentialManager.create(context.findActivity() ?: context) }.getOrNull()
    }
    var isLoading by remember { mutableStateOf(false) }

    Button(
        onClick = {
            if (isLoading) return@Button
            isLoading = true
            onAuthStart()
            onGoogleSignInClicked(
                context = context,
                credentialManager = credentialManager,
                onAuthSuccess = {
                    isLoading = false
                    onAuthSuccess()
                },
                onAuthError = { msg ->
                    isLoading = false
                    onAuthError(msg)
                },
                scope = scope,
                onAuthCancelled = {
                    isLoading = false
                    onAuthCancelled()
                },
                onBeforeLaunch = onBeforeLaunch,
            )
        },
        enabled = !isLoading,
        colors = ButtonDefaults.buttonColors(containerColor = OcAccent, contentColor = OcBg),
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("google_sign_in_button"),
    ) {
        if (isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = OcBg,
                    strokeWidth = 2.dp,
                )
                Text(
                    text = "Signing in…",
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                )
            }
        } else {
            Text(
                text = "Sign in with Google",
                fontFamily = JetBrainsMonoFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
            )
        }
    }
}

@Suppress("DiscouragedApi")
private fun resolveDefaultWebClientId(context: Context): String? {
    // Dynamic lookup keeps CI/open-source builds working when optional google-services.json is absent.
    val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
    if (resId == 0) return null
    return runCatching { context.getString(resId).takeIf { it.isNotBlank() } }.getOrNull()
}
