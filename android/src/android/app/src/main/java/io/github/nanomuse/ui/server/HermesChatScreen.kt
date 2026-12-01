package io.github.nanomuse.ui.server

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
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
import io.github.nanomuse.ui.avatar.AgentMood
import io.github.nanomuse.ui.home.MuseHeader
import io.github.nanomuse.ui.home.MuseRoundButton
import io.github.nanomuse.ui.home.MuseTones
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale

@Composable
fun HermesChatScreen(
    bottomBarHeight: Dp,
    onOpenDrawer: () -> Unit,
    onOpenServerSettings: () -> Unit,
    onOpenAgentProfile: () -> Unit = {},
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
    // Tool call cards are kept out of the main chat timeline and shown in AgentProfileScreen Tab 1.
    val visibleEvents = remember(events) {
        events.filterNot { it is HermesTimelineEvent.Tool }
    }
    val stream = state.activeStream

    LaunchedEffect(visibleEvents.size, stream?.text?.length) {
        val total = visibleEvents.size + (if (stream != null) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    val agentName = state.profile?.name?.ifBlank { null } ?: stringResource(R.string.app_name)
    val pendingCount = state.pendingApprovals.size
    val mood = when {
        state.authError || state.status.state == "error" -> AgentMood.ERROR
        state.status.isWaiting || pendingCount > 0 -> AgentMood.WAITING
        state.isActiveThreadWorking || state.status.isWorking -> AgentMood.WORKING
        else -> AgentMood.IDLE
    }
    val statusLine = when {
        state.authError -> stringResource(R.string.nm_server_auth_error)
        pendingCount > 0 -> stringResource(R.string.nm_server_approval_allow_once)
        state.isActiveThreadWorking || state.status.isWorking ->
            state.status.detail.ifBlank { stringResource(R.string.nm_server_thinking) }
        !state.connected -> stringResource(R.string.nm_devices_off)
        else -> null
    }
    val statusColor = when {
        state.authError -> MaterialTheme.colorScheme.error
        state.isActiveThreadWorking || state.status.isWorking || pendingCount > 0 -> MuseTones.action
        else -> ChatColors.secondaryText
    }
    val sideChatTitle = if (state.activeThread != HermesStatus.MAIN_THREAD) {
        state.activeThreadMeta?.title?.ifBlank { null } ?: state.activeThread
    } else {
        null
    }

    val density = LocalDensity.current
    var headerHeightPx by remember { mutableStateOf(0) }
    val headerHeightDp = with(density) { headerHeightPx.toDp() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ChatColors.background)
            .imePadding()
            .padding(bottom = bottomBarHeight),
    ) {
        // Timeline fills up to the top edge; MuseHeader floats over it with a soft top scrim
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (visibleEvents.isEmpty() && stream == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = headerHeightDp),
                    contentAlignment = Alignment.Center,
                ) {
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
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = if (headerHeightDp > 0.dp) headerHeightDp + 4.dp else 132.dp,
                        bottom = 10.dp,
                    ),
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
                    itemsIndexed(visibleEvents, key = { _, ev -> ev.id }) { idx, ev ->
                        val prev = visibleEvents.getOrNull(idx - 1)
                        val divider = formatDividerIfNeeded(prev?.ts, ev.ts)
                        if (divider != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = divider,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = ChatColors.secondaryText,
                                )
                            }
                        }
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
                    if (stream != null && (stream.text.isNotBlank() || stream.reasoning.isNotBlank())) {
                        item(key = "stream:${stream.id}") {
                            HermesStreamingBubble(stream = stream)
                        }
                    } else if (state.isActiveThreadWorking && pendingCount == 0) {
                        item(key = "typing_indicator") {
                            HermesTypingIndicatorBubble()
                        }
                    }
                }
            }

            // Soft top scrim so messages dissolve smoothly behind the floating avatar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (headerHeightDp > 0.dp) headerHeightDp + 18.dp else 148.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to ChatColors.background,
                            0.55f to ChatColors.background.copy(alpha = 0.72f),
                            1f to Color.Transparent,
                        ),
                    ),
            )

            // Floating Muse character avatar header — tapping avatar or name pill opens the 5-tab profile sheet
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .onSizeChanged { headerHeightPx = it.height },
            ) {
                MuseHeader(
                    mood = mood,
                    name = agentName,
                    statusLine = statusLine,
                    statusColor = statusColor,
                    onAvatarClick = onOpenAgentProfile,
                    onNameClick = onOpenAgentProfile,
                    leading = {
                        MuseRoundButton(
                            icon = Icons.Filled.Menu,
                            contentDescription = stringResource(R.string.nm_server_title),
                            onClick = onOpenDrawer,
                        )
                    },
                    trailing = {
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
                    },
                )

                if (!sideChatTitle.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MuseTones.fill.copy(alpha = 0.92f),
                        ) {
                            Text(
                                text = sideChatTitle,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = ChatColors.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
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
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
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
            }
        }

        // Composer — Muse pill bar
        Surface(
            color = MuseTones.surface,
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (input.isEmpty()) {
                        Text(
                            text = stringResource(R.string.nm_composer_placeholder),
                            color = ChatColors.secondaryText,
                            fontSize = 15.sp,
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        textStyle = TextStyle(
                            color = ChatColors.primaryText,
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                        ),
                        cursorBrush = SolidColor(MuseTones.action),
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.isActiveThreadWorking) {
                    Surface(
                        onClick = { HermesServerStore.stopThread(state.activeThread) },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Filled.Stop,
                                contentDescription = stringResource(R.string.nm_server_stop),
                                tint = MaterialTheme.colorScheme.onError,
                                modifier = Modifier.size(18.dp),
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
                        color = if (input.isNotBlank()) MuseTones.action else MuseTones.fill,
                        modifier = Modifier.size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.nm_server_send),
                                tint = if (input.isNotBlank()) MaterialTheme.colorScheme.onPrimary else ChatColors.secondaryText,
                                modifier = Modifier.size(18.dp),
                            )
                        }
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
                    color = MuseTones.action,
                    shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                    modifier = Modifier.widthIn(max = 316.dp),
                ) {
                    Text(
                        text = event.text,
                        color = androidx.compose.ui.graphics.Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }
        is HermesTimelineEvent.Assistant -> {
            if (event.text.isBlank() && event.reasoning.isBlank()) return
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                Surface(
                    color = MuseTones.bubble,
                    shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp),
                    modifier = Modifier.widthIn(max = 336.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (event.reasoning.isNotBlank()) {
                            ReasoningFold(reasoning = event.reasoning, initiallyExpanded = false)
                        }
                        if (event.text.isNotBlank()) {
                            Markdown(content = event.text)
                        }
                    }
                }
            }
        }
        is HermesTimelineEvent.Tool -> {
            // Filtered out from main chat timeline; displayed in AgentProfileScreen Tab 1.
        }
        is HermesTimelineEvent.Approval -> {
            ApprovalCard(event = event, onApprove = onApprove, onDeny = onDeny)
        }
        is HermesTimelineEvent.Notice -> {
            Surface(
                color = if (event.level == "error") {
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                } else {
                    MuseTones.surface
                },
                shape = RoundedCornerShape(14.dp),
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
                color = MuseTones.bubble,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.widthIn(max = 336.dp),
            ) {
                Text(
                    text = event.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ChatColors.primaryText,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        }
        is HermesTimelineEvent.Hold -> {
            Surface(
                color = MuseTones.surface,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${event.tool}: ${event.reason.ifBlank { event.status }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ChatColors.secondaryText,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        is HermesTimelineEvent.Artifact -> {
            Surface(
                color = MuseTones.surface,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${event.name} (${event.path})",
                    style = MaterialTheme.typography.bodySmall,
                    color = ChatColors.primaryText,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun HermesStreamingBubble(stream: HermesStream) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Surface(
            color = MuseTones.bubble,
            shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp),
            modifier = Modifier.widthIn(max = 336.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (stream.reasoning.isNotBlank()) {
                    ReasoningFold(reasoning = stream.reasoning, initiallyExpanded = !stream.ended && stream.text.isBlank())
                }
                if (stream.text.isNotBlank()) {
                    Markdown(content = stream.text)
                } else {
                    TypingDotsRow()
                }
            }
        }
    }
}

@Composable
private fun HermesTypingIndicatorBubble() {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Surface(
            color = MuseTones.bubble,
            shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp),
        ) {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                TypingDotsRow()
            }
        }
    }
}

@Composable
private fun TypingDotsRow() {
    val transition = rememberInfiniteTransition(label = "typingDots")
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until 3) {
            val alpha by transition.animateFloat(
                initialValue = 0.28f,
                targetValue = 0.92f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 520, delayMillis = i * 160),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot$i",
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(ChatColors.secondaryText.copy(alpha = alpha)),
            )
        }
    }
}

@Composable
private fun ReasoningFold(reasoning: String, initiallyExpanded: Boolean) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    Surface(
        color = MuseTones.surface.copy(alpha = 0.7f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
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
                    modifier = Modifier.size(16.dp),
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

private const val DIVIDER_GAP_MS = 15L * 60L * 1000L

private fun parseIsoMillis(ts: String?): Long? {
    if (ts.isNullOrBlank()) return null
    return runCatching { Instant.parse(ts).toEpochMilli() }.getOrNull()
}

private fun formatDividerIfNeeded(prevTs: String?, curTs: String?): String? {
    val cur = parseIsoMillis(curTs) ?: return null
    val prev = parseIsoMillis(prevTs)
    if (prev != null && (cur - prev) < DIVIDER_GAP_MS) return null
    val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
    return fmt.format(Date(cur)).uppercase(Locale.getDefault())
}
