package io.github.nanomuse.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.server.HermesServerConfig
import io.github.nanomuse.server.HermesServerStore
import io.github.nanomuse.ui.home.MuseTones
import io.github.nanomuse.ui.muse.MuseCaption
import io.github.nanomuse.ui.muse.MuseCard
import io.github.nanomuse.ui.muse.MuseGap
import io.github.nanomuse.ui.muse.MuseRow
import io.github.nanomuse.ui.muse.MuseRowDivider
import io.github.nanomuse.ui.muse.MuseTopAppBar
import kotlinx.coroutines.launch

const val ROUTE_HERMES_SERVER = "nanomuse_hermes_server"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HermesServerSettingsScreen(
    onBack: () -> Unit,
    onConnected: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snap by HermesServerConfig.snapshot.collectAsState()
    val serverState by HermesServerStore.state.collectAsState()

    var enabled by remember(snap.enabled) { mutableStateOf(snap.enabled) }
    var urlInput by remember(snap.serverUrl) { mutableStateOf(snap.serverUrl) }
    var tokenInput by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    fun connectAndSave() {
        if (testing) return
        val effectiveToken = tokenInput.trim().ifEmpty { HermesServerConfig.token(context) }
        val normalizedUrl = HermesServerConfig.normalizeUrl(urlInput)
        if (normalizedUrl.isBlank()) {
            statusMessage = context.getString(R.string.nm_network_invalid)
            statusIsError = true
            return
        }
        testing = true
        statusMessage = null
        scope.launch {
            HermesServerStore.testConnection(normalizedUrl, effectiveToken)
                .onSuccess { state ->
                    HermesServerConfig.save(
                        context = context,
                        enabled = true,
                        serverUrl = normalizedUrl,
                        token = if (tokenInput.isNotBlank()) tokenInput.trim() else null,
                    )
                    HermesServerConfig.updateRuntimeCapabilities(context, state.engine, state.features)
                    HermesServerStore.reconnect(context)
                    enabled = true
                    tokenInput = ""
                    statusIsError = false
                    statusMessage = context.getString(
                        R.string.nm_server_connected_info,
                        state.engine.wire,
                        state.version.ifBlank { "ok" },
                    )
                    testing = false
                    onConnected?.invoke()
                }
                .onFailure { err ->
                    statusIsError = true
                    statusMessage = err.message ?: context.getString(R.string.nm_hub_err_generic)
                    testing = false
                }
        }
    }

    Scaffold(
        containerColor = MuseTones.canvas,
        topBar = {
            MuseTopAppBar(
                title = { Text(stringResource(R.string.nm_server_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(Modifier.height(8.dp))
            MuseCaption(stringResource(R.string.nm_server_section))
            MuseCard {
                MuseRow(
                    title = stringResource(R.string.nm_server_mode_switch),
                    value = stringResource(R.string.nm_server_mode_sub),
                    chevron = false,
                    onClick = {
                        val next = !enabled
                        enabled = next
                        HermesServerConfig.save(context, enabled = next, serverUrl = urlInput)
                        if (next) HermesServerStore.reconnect(context) else HermesServerStore.disconnect()
                    },
                    trailing = {
                        Switch(
                            checked = enabled,
                            onCheckedChange = { next ->
                                enabled = next
                                HermesServerConfig.save(context, enabled = next, serverUrl = urlInput)
                                if (next) HermesServerStore.reconnect(context) else HermesServerStore.disconnect()
                            },
                        )
                    },
                )
                MuseRowDivider(inset = 16.dp)
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it.trim() },
                        label = { Text(stringResource(R.string.nm_server_url_label)) },
                        placeholder = { Text(stringResource(R.string.nm_server_url_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text(stringResource(R.string.nm_server_token_label)) },
                        placeholder = {
                            if (snap.hasToken) {
                                Text(stringResource(R.string.nm_server_token_saved_hint))
                            }
                        },
                        singleLine = true,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { showToken = !showToken }) {
                                Icon(
                                    imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = null,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = ::connectAndSave,
                            enabled = !testing && urlInput.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (testing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Text(stringResource(R.string.nm_server_connect))
                            }
                        }
                        if (snap.enabled || snap.hasToken) {
                            OutlinedButton(
                                onClick = {
                                    enabled = false
                                    tokenInput = ""
                                    statusMessage = null
                                    HermesServerConfig.disconnect(context)
                                    HermesServerStore.disconnect()
                                },
                            ) {
                                Text(stringResource(R.string.nm_server_disconnect))
                            }
                        }
                    }
                    val activeMsg = statusMessage ?: when {
                        serverState.authError -> stringResource(R.string.nm_server_auth_error)
                        serverState.loaded -> stringResource(
                            R.string.nm_server_connected_info,
                            serverState.engine.wire,
                            serverState.version.ifBlank { "ok" },
                        )
                        else -> null
                    }
                    if (!activeMsg.isNullOrBlank()) {
                        Text(
                            text = activeMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusIsError || serverState.authError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                }
            }
            MuseGap()
            MuseCaption(stringResource(R.string.nm_server_hint))
            Spacer(Modifier.height(24.dp))
        }
    }
}
