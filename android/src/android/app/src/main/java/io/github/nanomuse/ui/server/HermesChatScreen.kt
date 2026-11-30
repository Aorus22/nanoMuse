package io.github.nanomuse.ui.server

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.m3.Markdown
import com.openminis.app.R
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.server.HermesServerStore
import io.github.nanomuse.server.HermesStatus
import io.github.nanomuse.server.HermesStream
import io.github.nanomuse.server.HermesTimelineEvent
import io.github.nanomuse.server.HermesToolStatus
import io.github.nanomuse.ui.home.MuseRoundButton
import java.util.Locale

@Composable
fun HermesChatScreen(
    bottomBarHeight: Dp,
    onOpenDrawer: () -> Unit,
    onOpenServerSettings: () -> Unit,
) {
    val context = LocalContext.current
    val state by HermesServerStore.state.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        HermesServerStore.ensureConnected(context)
    }

    val events = state.activeEvents
    val stream = state.activeStream

    LaunchedEffect(events.size, stream?.text?.length) {
        val total = events.size + (if (stream != null) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ChatColors.background)
            .statusBarsPadding()
            .imePadding()
            .padding(bottom = bottomBarHeight),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MuseRoundButton(
                icon = Icons.Filled.Menu,
                contentDescription = stringResource(R.string.nm_server_title),
                onClick = onOpenDrawer,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                val threadTitle = state.activeThreadMeta?.title?.ifBlank { null }
                    ?: if (state.activeThread == HermesStatus.MAIN_THREAD) {
                        stringResource(R.string.nm_drawer_main_chat)
                    } else {
                        state.activeThread
                    }
                Text(
                    text = threadTitle,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ChatColors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = when {
                    state.authError -> stringResource(R.string.nm_server_auth_error)
                    state.status.isWorking -> state.status.detail.ifBlank { stringResource(R.string.nm_server_thinking) }
                    state.connected -> "${state.engine.wire} · ${state.version.ifBlank { "online" }}"
                    else -> stringResource(R.string.nm_devices_off)
                }
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = if (state.authError) MaterialTheme.colorScheme.error else ChatColors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                MuseRoundButton(
                    icon = Icons.Filled.MoreHoriz,
                    contentDescription = stringResource(R.string.nm_more),
                    onClick = { menuOpen = true },
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.nm_server_clear_chat)) },
                        onClick = {
                            menuOpen = false
                            HermesServerStore.clearThread(state.activeThread)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.nm_server_title)) },
                        leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onOpenServerSettings()
                        },
                    )
                }
            }
        }

        if (state.authError) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.nm_server_auth_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onOpenServerSettings) {
                        Text(stringResource(R.string.nm_server_title))
                    }
                }
            }
        }

        state.error?.takeIf { it.isNotBlank() }?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        // Timeline
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (events.isEmpty() && stream == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (state.loadingThread == state.activeThread) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    } else {
                        Text(
                            text = stringResource(R.string.nm_server_empty_chat),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ChatColors.secondaryText,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (state.activeHasMore) {
                        item(key = "load_more") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = {
                                    val firstTs = events.firstOrNull()?.ts
                                    HermesServerStore.loadThreadEvents(state.activeThread, before = firstTs)
                                }) {
                                    Text(stringResource(R.string.nm_server_load_older))
                                }
                            }
                        }
                    }
                    items(events, key = { it.id }) { ev ->
                        HermesEventItem(
                            event = ev,
                            onApprove = { id, scopeChoice ->
                                HermesServerStore.decideApproval(id, approved = true, scopeChoice = scopeChoice)
                            },
                            onDeny = { id ->
                                HermesServerStore.decideApproval(id, approved = false)
                            },
                        )
                    }
                    if (stream != null) {
                        item(key = "stream:${stream.id}") {
                            HermesStreamingBubble(stream = stream)
                        }
                    }
                }
            }
        }

        // Composer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text(stringResource(R.string.nm_composer_placeholder)) },
                maxLines = 5,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f),
            )
            if (state.isActiveThreadWorking) {
                Surface(
                    onClick = { HermesServerStore.stopThread(state.activeThread) },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.Stop,
                            contentDescription = stringResource(R.string.nm_server_stop),
                            tint = MaterialTheme.colorScheme.onError,
                        )
                    }
                }
            } else {
                Surface(
                    onClick = {
                        val text = input.trim()
                        if (text.isNotEmpty()) {
                            input = ""
                            val lang = Locale.getDefault().toLanguageTag()
                            HermesServerStore.sendMessage(state.activeThread, text, language = lang)
                        }
                    },
                    shape = CircleShape,
                    color = if (input.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = stringResource(R.string.nm_server_send),
                            tint = if (input.isNotBlank()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesEventItem(
    event: HermesTimelineEvent,
    onApprove: (id: String, scopeChoice: String) -> Unit,
    onDeny: (id: String) -> Unit,
) {
    when (event) {
        is HermesTimelineEvent.User -> {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                    modifier = Modifier.widthIn(max = 320.dp),
                ) {
                    Text(
                        text = event.text,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }
        is HermesTimelineEvent.Assistant -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (event.reasoning.isNotBlank()) {
                    ReasoningFold(reasoning = event.reasoning, initiallyExpanded = false)
                }
                if (event.text.isNotBlank()) {
                    Markdown(
                        content = event.text,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        is HermesTimelineEvent.Tool -> {
            ToolCallCard(event)
        }
        is HermesTimelineEvent.Approval -> {
            ApprovalCard(event = event, onApprove = onApprove, onDeny = onDeny)
        }
        is HermesTimelineEvent.Notice -> {
            Surface(
                color = if (event.level == "error") {
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = event.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (event.level == "error") MaterialTheme.colorScheme.onErrorContainer else ChatColors.secondaryText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        is HermesTimelineEvent.Question -> {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = event.text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        is HermesTimelineEvent.Hold -> {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${event.tool}: ${event.reason.ifBlank { event.status }}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        is HermesTimelineEvent.Artifact -> {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${event.name} (${event.path})",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun HermesStreamingBubble(stream: HermesStream) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (stream.reasoning.isNotBlank()) {
            ReasoningFold(reasoning = stream.reasoning, initiallyExpanded = !stream.ended && stream.text.isBlank())
        }
        if (stream.text.isNotBlank()) {
            Markdown(
                content = stream.text,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.nm_server_thinking),
                    style = MaterialTheme.typography.bodySmall,
                    color = ChatColors.secondaryText,
                )
            }
        }
    }
}

@Composable
private fun ReasoningFold(reasoning: String, initiallyExpanded: Boolean) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.nm_server_thinking),
                    style = MaterialTheme.typography.labelMedium,
                    color = ChatColors.secondaryText,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = ChatColors.secondaryText,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = reasoning,
                    style = MaterialTheme.typography.bodySmall,
                    color = ChatColors.secondaryText,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ToolCallCard(event: HermesTimelineEvent.Tool) {
    var expanded by remember { mutableStateOf(false) }
    val statusLabel = when (event.status) {
        HermesToolStatus.RUNNING -> stringResource(R.string.nm_server_tool_running)
        HermesToolStatus.OK -> stringResource(R.string.nm_server_tool_ok)
        HermesToolStatus.ERROR -> stringResource(R.string.nm_server_tool_error)
        HermesToolStatus.BLOCKED -> stringResource(R.string.nm_server_tool_blocked)
    }
    val statusIcon = when (event.status) {
        HermesToolStatus.RUNNING -> Icons.Outlined.Build
        HermesToolStatus.OK -> Icons.Outlined.CheckCircle
        HermesToolStatus.ERROR -> Icons.Outlined.ErrorOutline
        HermesToolStatus.BLOCKED -> Icons.Outlined.Lock
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (event.status == HermesToolStatus.RUNNING) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = if (event.status == HermesToolStatus.OK) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = event.title.ifBlank { event.summary.ifBlank { event.tool } },
                        style = MaterialTheme.typography.labelLarge,
                        color = ChatColors.primaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${event.tool} · $statusLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = ChatColors.secondaryText,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = ChatColors.secondaryText,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (event.argsJson.isNotBlank()) {
                        Text(
                            text = event.argsJson,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = ChatColors.secondaryText,
                        )
                    }
                    if (event.error.isNotBlank()) {
                        Text(
                            text = event.error,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (event.output.isNotBlank()) {
                        Text(
                            text = event.output,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = ChatColors.primaryText,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ApprovalCard(
    event: HermesTimelineEvent.Approval,
    onApprove: (id: String, scopeChoice: String) -> Unit,
    onDeny: (id: String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = event.summary.ifBlank { event.tool },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            if (event.purpose.isNotBlank()) {
                Text(
                    text = event.purpose,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            (event.reasons + event.warnings).forEach { line ->
                Text(
                    text = "• $line",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                )
            }
            if (event.argsJson.isNotBlank()) {
                Text(
                    text = event.argsJson,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                )
            }
            if (event.isPending) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onApprove(event.id, event.grantOptions.firstOrNull() ?: "once") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.nm_server_approval_allow_once))
                    }
                    OutlinedButton(
                        onClick = { onDeny(event.id) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.nm_server_approval_deny))
                    }
                }
            } else {
                Text(
                    text = if (event.status == "approved") {
                        stringResource(R.string.nm_server_approval_approved)
                    } else {
                        stringResource(R.string.nm_server_approval_denied)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}
