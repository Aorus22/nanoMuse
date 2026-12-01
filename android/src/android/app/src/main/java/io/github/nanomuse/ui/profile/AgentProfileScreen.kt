package io.github.nanomuse.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.agent.SoulStore
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskStore
import com.openminis.app.ui.scheduled.formatScheduleSummary
import io.github.nanomuse.guard.Grant
import io.github.nanomuse.guard.Grants
import io.github.nanomuse.guard.RiskClass
import io.github.nanomuse.guard.RiskText
import io.github.nanomuse.sysfiles.SystemFiles
import io.github.nanomuse.ui.avatar.AgentAvatar
import io.github.nanomuse.ui.avatar.AgentMood
import io.github.nanomuse.ui.avatar.AvatarShareSheet
import io.github.nanomuse.ui.avatar.OwnClipChooserHost
import io.github.nanomuse.ui.avatar.rememberOwnClipChooser
import io.github.nanomuse.ui.home.MuseRoundButton
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

const val ROUTE_AGENT_PROFILE = "nanomuse/profile"

/**
 * Muse's agent page — tap the face to get here: the face with its edit badge, the name,
 * "online", and four panes: what it did today, the approvals it holds, its daily routines,
 * and its soul & memory. The pen on the face offers "Change avatar" (back to the chat with the
 * request pre-typed), "Edit name", a clip of your own as the face, and the studio.
 */
@Composable
fun AgentProfileScreen(
    chatRepository: ChatRepository,
    onBack: () -> Unit,
    onEditName: () -> Unit,
    onChangeAvatar: () -> Unit,
    onOpenAvatarStudio: () -> Unit,
    onOpenSession: (String) -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenRoutines: () -> Unit,
    onOpenSystemFile: (SystemFiles) -> Unit,
) {
    val context = LocalContext.current
    val directCfg by io.github.nanomuse.server.HermesServerConfig.snapshot.collectAsState()
    val hermesState by io.github.nanomuse.server.HermesServerStore.state.collectAsState()
    val soul by SoulStore.cachedMetadata.collectAsState()
    val name = if (directCfg.enabled) {
        hermesState.profile?.name?.trim()?.ifEmpty { null }
            ?: soul.name.trim().ifEmpty { stringResource(R.string.app_name) }
    } else {
        soul.name.trim().ifEmpty { stringResource(R.string.app_name) }
    }
    val mood = if (directCfg.enabled) {
        when {
            hermesState.authError || hermesState.status.state == "error" -> AgentMood.ERROR
            hermesState.status.isWaiting || hermesState.pendingApprovals.isNotEmpty() -> AgentMood.WAITING
            hermesState.status.isWorking -> AgentMood.WORKING
            else -> AgentMood.IDLE
        }
    } else {
        AgentMood.IDLE
    }
    val statusText = if (directCfg.enabled) {
        when {
            hermesState.authError -> stringResource(R.string.nm_server_auth_error)
            hermesState.status.isWorking -> hermesState.status.detail.ifBlank { stringResource(R.string.nm_server_thinking) }
            hermesState.connected -> stringResource(R.string.nm_profile_online)
            else -> stringResource(R.string.nm_devices_off)
        }
    } else {
        stringResource(R.string.nm_profile_online)
    }

    LaunchedEffect(directCfg.enabled) {
        if (directCfg.enabled) {
            io.github.nanomuse.server.HermesServerStore.ensureConnected(context)
            io.github.nanomuse.server.HermesServerStore.refreshProfileData()
        }
    }

    var pane by rememberSaveable { mutableIntStateOf(0) }
    var penMenu by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    // A clip of the person's own as the face (#324), offered under the pen as well.
    val ownClip by io.github.nanomuse.avatar.OwnClip.current.collectAsState()
    val clipChooser = rememberOwnClipChooser()

    Scaffold(containerColor = MuseTones.canvas) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // ×, the face with its pen, share.
            Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                MuseRoundButton(
                    icon = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.nm_back),
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 16.dp),
                )
                MuseRoundButton(
                    icon = Icons.Outlined.Share,
                    contentDescription = stringResource(R.string.nm_avatar_share_button),
                    onClick = { share = true },
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 16.dp),
                )
                Box(Modifier.align(Alignment.TopCenter)) {
                    AgentAvatar(
                        mood = mood,
                        size = 72.dp,
                        contentDescription = stringResource(R.string.nm_avatar_content_description),
                        onClick = { penMenu = true },
                    )
                    // The pen badge, bottom-right of the face.
                    Box(Modifier.align(Alignment.BottomEnd)) {
                        Surface(
                            onClick = { penMenu = true },
                            shape = CircleShape,
                            color = MuseTones.surface,
                            shadowElevation = 2.dp,
                            modifier = Modifier.size(24.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.nm_profile_edit), modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                        DropdownMenu(expanded = penMenu, onDismissRequest = { penMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.nm_profile_change_avatar)) },
                                onClick = { penMenu = false; onChangeAvatar() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.nm_profile_edit_name)) },
                                onClick = { penMenu = false; onEditName() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.nm_own_clip_menu)) },
                                onClick = { penMenu = false; clipChooser.choose() },
                            )
                            if (ownClip != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.nm_own_clip_default)) },
                                    onClick = { penMenu = false; io.github.nanomuse.avatar.OwnClip.clear() },
                                )
                            }
                            if (!directCfg.enabled || hermesState.features.avatarStudio) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.nm_profile_avatar_studio), color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                    onClick = { penMenu = false; onOpenAvatarStudio() },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(name, fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(statusText, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(18.dp))

            PaneSwitch(
                selected = pane,
                onSelect = { pane = it },
                icons = listOf(
                    Icons.AutoMirrored.Outlined.List,
                    Icons.Outlined.VerifiedUser,
                    Icons.Outlined.DesktopWindows,
                    Icons.Outlined.Schedule,
                    Icons.Outlined.Fingerprint,
                ),
                labels = listOf(
                    stringResource(R.string.nm_profile_pane_activity),
                    stringResource(R.string.nm_profile_pane_approvals),
                    "Live Browser",
                    stringResource(R.string.nm_profile_pane_daily),
                    stringResource(R.string.nm_profile_pane_soul),
                ),
            )
            Spacer(Modifier.height(20.dp))

            if (directCfg.enabled) {
                when (pane) {
                    0 -> HermesActivityPane(
                        turns = hermesState.mergedActivityTurns,
                        loading = hermesState.loadingProfileData,
                        onOpenThread = { tid ->
                            io.github.nanomuse.server.HermesServerStore.selectThread(tid)
                            onBack()
                        },
                    )
                    1 -> HermesApprovalsPane(
                        pending = hermesState.pendingApprovals,
                        onApprove = { id, scope ->
                            io.github.nanomuse.server.HermesServerStore.decideApproval(id, approved = true, scopeChoice = scope)
                        },
                        onDeny = { id ->
                            io.github.nanomuse.server.HermesServerStore.decideApproval(id, approved = false)
                        },
                    )
                    2 -> HermesMonitorPane(
                        serverUrl = directCfg.serverUrl,
                        liveVncEnabled = hermesState.features.liveVnc,
                    )
                    3 -> HermesDailyPane(
                        reminders = hermesState.reminders,
                        loading = hermesState.loadingProfileData,
                    )
                    else -> HermesSoulMemoryPane(
                        name = name,
                        role = hermesState.profile?.role.orEmpty(),
                        memories = hermesState.memories,
                        loading = hermesState.loadingProfileData,
                    )
                }
            } else {
                when (pane) {
                    0 -> ActivityPane(chatRepository, onOpenSession)
                    1 -> ApprovalsPane(onOpenPermissions)
                    2 -> EmptyNote(stringResource(R.string.nm_devices_off))
                    3 -> DailyPane(onOpenRoutines)
                    else -> SoulPane(name, onEditName, onOpenSystemFile)
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
    if (share) AvatarShareSheet(onDismiss = { share = false })
    OwnClipChooserHost(clipChooser)
}

/** Muse's four-way segmented control: glyphs on a white bar, a grey pill under the current one. */
@Composable
private fun PaneSwitch(selected: Int, onSelect: (Int) -> Unit, icons: List<ImageVector>, labels: List<String>) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MuseTones.surface,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Row(Modifier.padding(4.dp)) {
            icons.forEachIndexed { i, icon ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (i == selected) MuseTones.fill else Color.Transparent)
                        .clickable { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = labels.getOrNull(i), tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 15.sp,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun EmptyNote(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

// ── activity ────────────────────────────────────────────────────────────────

private data class ActivityEntry(val time: Long, val title: String, val subtitle: String, val sessionId: String)

@Composable
private fun ActivityPane(chatRepository: ChatRepository, onOpenSession: (String) -> Unit) {
    val context = LocalContext.current
    val sessions by chatRepository.observeSessions().collectAsState(initial = null)
    val entries by produceState<List<ActivityEntry>?>(initialValue = null, sessions) {
        val list = sessions ?: return@produceState
        value = withContext(Dispatchers.IO) { loadActivity(chatRepository, list) }
    }
    val list = entries
    when {
        list == null -> Unit
        list.isEmpty() -> EmptyNote(stringResource(R.string.nm_profile_activity_empty))
        else -> {
            val groups = list.groupBy { dayLabel(context, it.time) }
            groups.forEach { (label, items) ->
                SectionLabel(label)
                items.forEach { e ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenSession(e.sessionId) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier.size(36.dp).clip(CircleShape).background(Color(0xFFE6E3F2)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.Widgets, contentDescription = null, tint = Color(0xFF6B5FA5), modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(e.title, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (e.subtitle.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(e.subtitle, fontSize = 14.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(timeLabel(e.time), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/**
 * The last two days of conversation as a log: each request the user made, with what the agent
 * did about it (its tool titles, or the first line of its answer).
 */
private suspend fun loadActivity(
    chatRepository: ChatRepository,
    sessions: List<com.openminis.app.data.db.ChatSessionEntity>,
): List<ActivityEntry> {
    val since = startOfDay(System.currentTimeMillis()) - 24L * 60 * 60 * 1000
    val recent = sessions.filter { it.updatedAt >= since }.sortedByDescending { it.updatedAt }.take(12)
    val out = ArrayList<ActivityEntry>()
    for (s in recent) {
        val messages = runCatching { chatRepository.loadMessages(s.id) }.getOrDefault(emptyList())
        var i = 0
        while (i < messages.size) {
            val m = messages[i]
            if (m.role == "user" && m.createdAt >= since) {
                val title = firstLine(userText(m.partsJson))
                if (title.isNotBlank()) {
                    val doing = ArrayList<String>()
                    var j = i + 1
                    while (j < messages.size && messages[j].role != "user") {
                        doing += assistantSummary(messages[j].partsJson)
                        j++
                    }
                    val tools = doing.filter { it.startsWith("\u0001") }.map { it.drop(1) }
                    val texts = doing.filter { !it.startsWith("\u0001") && it.isNotBlank() }
                    val subtitle = when {
                        tools.isNotEmpty() -> tools.distinct().take(3).joinToString(" · ")
                        texts.isNotEmpty() -> firstLine(texts.last())
                        else -> ""
                    }
                    out += ActivityEntry(m.createdAt, title, subtitle, s.id)
                }
            }
            i++
        }
    }
    return out.sortedByDescending { it.time }.take(60)
}

private fun userText(partsJson: String): String = runCatching {
    val arr = org.json.JSONArray(partsJson)
    buildString {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("type") == "text") append(o.optString("value"))
        }
    }
}.getOrDefault("")
    .replace(Regex("<system-reminder>[\\s\\S]*?</system-reminder>"), "")
    .replace(Regex("<user-attached-files>[\\s\\S]*?</user-attached-files>"), "")
    .trim()

/** Tool titles are returned with a \u0001 prefix so the caller can tell them from prose. */
private fun assistantSummary(partsJson: String): String = runCatching {
    val arr = org.json.JSONArray(partsJson)
    var text = ""
    val tools = ArrayList<String>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        when (o.optString("type")) {
            "text" -> if (text.isBlank()) text = o.optString("value")
            "toolUse" -> o.optJSONObject("value")?.let { tu ->
                val title = runCatching { org.json.JSONObject(tu.optString("input", "")).optString("tool_title", "") }.getOrDefault("")
                tools += title.ifBlank { tu.optString("name", "") }
            }
        }
    }
    if (tools.isNotEmpty()) "\u0001" + tools.first() else text
}.getOrDefault("")

private fun firstLine(text: String): String {
    val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("```") } ?: ""
    return if (line.length > 72) line.take(72).trimEnd() + "…" else line
}

private fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun dayLabel(context: android.content.Context, ms: Long): String {
    val today = startOfDay(System.currentTimeMillis())
    return when {
        ms >= today -> context.getString(R.string.nm_profile_today)
        ms >= today - 24L * 60 * 60 * 1000 -> context.getString(R.string.nm_profile_yesterday)
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
    }
}

private fun timeLabel(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

// ── approvals ───────────────────────────────────────────────────────────────

@Composable
private fun ApprovalsPane(onOpenPermissions: () -> Unit) {
    val context = LocalContext.current
    val grants by Grants.always.collectAsState()
    if (grants.isEmpty()) {
        EmptyNote(stringResource(R.string.nm_profile_approvals_empty))
    } else {
        SectionLabel(stringResource(R.string.nm_profile_approvals_always))
        grants.sortedByDescending { it.grantedAt }.forEach { g -> GrantRow(g) }
    }
    Spacer(Modifier.height(8.dp))
    ManageRow(stringResource(R.string.nm_profile_manage_permissions), onOpenPermissions)
}

@Composable
private fun GrantRow(g: Grant) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(CircleShape).background(Color(0xFFDDEBFA)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (g.riskClass == RiskClass.MONEY) Icons.Outlined.Payments else Icons.Outlined.VerifiedUser,
                contentDescription = null, tint = Color(0xFF2F5FA8), modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                g.label.ifBlank { RiskText.classLabel(context, g.riskClass) },
                fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(R.string.nm_profile_always_allowed, RiskText.targetLabel(context, g.target) ?: g.target ?: ""),
                fontSize = 14.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(SystemFiles.relative(context, g.grantedAt), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ManageRow(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MuseTones.surface,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp).heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f))
        }
    }
}

// ── daily ───────────────────────────────────────────────────────────────────

@Composable
private fun DailyPane(onOpenRoutines: () -> Unit) {
    val context = LocalContext.current
    val tasks = remember { ScheduledTaskStore(context).all().filterNot { it.hidden }.sortedBy { it.timeOfDayHour * 60 + it.timeOfDayMinute } }
    if (tasks.isEmpty()) {
        EmptyNote(stringResource(R.string.nm_profile_daily_empty))
    } else {
        SectionLabel(stringResource(R.string.nm_profile_pane_daily))
        tasks.forEach { t -> RoutineRow(t, onOpenRoutines) }
    }
    Spacer(Modifier.height(8.dp))
    ManageRow(stringResource(R.string.nm_profile_manage_routines), onOpenRoutines)
}

@Composable
private fun RoutineRow(t: ScheduledTask, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFFBEFC7)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Schedule, contentDescription = null, tint = Color(0xFF9A6B12), modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(t.label, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                if (t.enabled) formatScheduleSummary(t) else stringResource(R.string.nm_routine_paused) + " · " + formatScheduleSummary(t),
                fontSize = 14.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f))
    }
}

// ── soul & memory ───────────────────────────────────────────────────────────

@Composable
private fun SoulPane(name: String, onEditName: () -> Unit, onOpenSystemFile: (SystemFiles) -> Unit) {
    val context = LocalContext.current
    SectionLabel(name)
    Spacer(Modifier.height(4.dp))
    Surface(
        onClick = onEditName,
        shape = RoundedCornerShape(16.dp),
        color = MuseTones.surface,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Row(Modifier.height(50.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.nm_profile_edit), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val fmt = remember { DateFormat.getDateInstance(DateFormat.SHORT) }
        FileCard(
            title = stringResource(R.string.nm_profile_card_soul),
            date = SystemFiles.SOUL.lastModified(context)?.let { fmt.format(Date(it)) } ?: "",
            colors = listOf(Color(0xFF7D6BC7), Color(0xFF574494)),
            modifier = Modifier.weight(1f),
            onClick = { onOpenSystemFile(SystemFiles.SOUL) },
        )
        FileCard(
            title = stringResource(R.string.nm_profile_card_memory),
            date = SystemFiles.MEMORY.lastModified(context)?.let { fmt.format(Date(it)) } ?: "",
            colors = listOf(Color(0xFFB0413E), Color(0xFF7A1F1F)),
            modifier = Modifier.weight(1f),
            onClick = { onOpenSystemFile(SystemFiles.MEMORY) },
        )
    }
}

@Composable
private fun FileCard(title: String, date: String, colors: List<Color>, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(130.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.verticalGradient(colors))
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Column {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Spacer(Modifier.height(2.dp))
            Text(stringResource(R.string.nm_profile_handle_with_care), fontSize = 11.sp, color = Color.White.copy(alpha = 0.85f))
        }
        Text(date, fontSize = 12.sp, color = Color.White.copy(alpha = 0.9f), modifier = Modifier.align(Alignment.BottomStart))
    }
}

// ── Hermes Server mode panes (5 tabs) ───────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HermesActivityPane(
    turns: List<io.github.nanomuse.server.HermesActivityTurn>,
    loading: Boolean,
    onOpenThread: (String) -> Unit,
) {
    val context = LocalContext.current
    var selectedTurn by remember { mutableStateOf<io.github.nanomuse.server.HermesActivityTurn?>(null) }

    when {
        loading && turns.isEmpty() -> {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        turns.isEmpty() -> EmptyNote(stringResource(R.string.nm_profile_activity_empty))
        else -> {
            val grouped = remember(turns) {
                turns.groupBy { item ->
                    val millis = parseHermesMillis(item.ts)
                    if (millis != null) dayLabel(context, millis) else "Recent"
                }
            }
            grouped.forEach { (label, items) ->
                SectionLabel(label)
                items.forEach { turn ->
                    val isBrowser = turn.category == "browser"
                    val isTerminal = turn.category == "terminal"
                    val badgeBg = if (isBrowser) Color(0xFF1A3A6E) else Color(0xFF7B7F94)
                    val badgeTint = if (isBrowser) Color(0xFF72B4FF) else Color.White
                    val icon = when {
                        isBrowser -> Icons.Outlined.Language
                        isTerminal -> Icons.Outlined.Terminal
                        else -> Icons.Outlined.Widgets
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedTurn = turn }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(if (isBrowser) RoundedCornerShape(10.dp) else CircleShape)
                                .background(badgeBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, contentDescription = null, tint = badgeTint, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = turn.title.ifBlank { turn.sessionTitle.ifBlank { "Task" } },
                                fontSize = 16.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = turn.subtitle.ifBlank {
                                if (turn.steps.isNotEmpty()) "${turn.steps.size} steps" else ""
                            }
                            if (sub.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = sub,
                                    fontSize = 14.sp,
                                    lineHeight = 19.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val millis = parseHermesMillis(turn.ts)
                            val meta = listOfNotNull(
                                millis?.let { timeLabel(it) },
                                if (turn.steps.isNotEmpty()) "${turn.steps.size} tools" else null,
                            ).joinToString(" · ")
                            if (meta.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = meta,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    selectedTurn?.let { turn ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { selectedTurn = null },
            sheetState = sheetState,
            containerColor = MuseTones.surface,
        ) {
            HermesTurnDetailContent(
                turn = turn,
                onOpenChat = {
                    selectedTurn = null
                    onOpenThread(turn.threadId)
                },
            )
        }
    }
}

@Composable
private fun HermesTurnDetailContent(
    turn: io.github.nanomuse.server.HermesActivityTurn,
    onOpenChat: () -> Unit,
) {
    val isCompleted = !turn.status.equals("running", ignoreCase = true)
    val millis = parseHermesMillis(turn.ts)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = if (isCompleted) Color(0xFF173A26) else Color(0xFF1A3A6E),
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = if (isCompleted) "Completed" else "Running",
                    color = if (isCompleted) Color(0xFF34D399) else Color(0xFF72B4FF),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            if (millis != null) {
                Text(
                    text = timeLabel(millis),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = turn.title.ifBlank { turn.sessionTitle.ifBlank { "Task" } },
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (turn.subtitle.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = turn.subtitle,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
            )
        }
        if (turn.reply.isNotBlank() && turn.reply != turn.subtitle) {
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MuseTones.hairline)
            Spacer(Modifier.height(14.dp))
            Text(
                text = turn.reply,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (turn.steps.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text(
                text = (turn.sessionTitle.ifBlank { "MAIN" }).uppercase(),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(12.dp))
            var expandedStepKey by remember(turn.id) { mutableStateOf<String?>(null) }
            turn.steps.forEachIndexed { idx, step ->
                val stepKey = step.id.ifBlank { "$idx" }
                val expanded = expandedStepKey == stepKey
                Surface(
                    color = if (expanded) MuseTones.fill.copy(alpha = 0.65f) else Color.Transparent,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { expandedStepKey = if (expanded) null else stepKey },
                ) {
                    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = Color(0xFF22C55E),
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(16.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = step.title.ifBlank { step.tool },
                                    fontSize = 14.5.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                val detail = step.summary.ifBlank { step.tool }
                                if (detail.isNotBlank() && detail != step.title) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = detail,
                                        fontSize = 13.5.sp,
                                        lineHeight = 18.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = if (expanded) 10 else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        AnimatedVisibility(visible = expanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 28.dp, top = 8.dp, end = 4.dp, bottom = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "${step.tool} · ${step.status.name.lowercase()}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (step.argsJson.isNotBlank()) {
                                    Surface(
                                        color = MuseTones.canvas.copy(alpha = 0.7f),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = step.argsJson,
                                            fontSize = 11.5.sp,
                                            lineHeight = 16.sp,
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(8.dp),
                                        )
                                    }
                                }
                                if (step.output.isNotBlank()) {
                                    Surface(
                                        color = MuseTones.canvas.copy(alpha = 0.7f),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = step.output,
                                            fontSize = 11.5.sp,
                                            lineHeight = 16.sp,
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        OutlinedButton(
            onClick = onOpenChat,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Buka percakapan")
        }
    }
}

@Composable
private fun HermesApprovalsPane(
    pending: List<io.github.nanomuse.server.HermesTimelineEvent.Approval>,
    onApprove: (id: String, scope: String) -> Unit,
    onDeny: (id: String) -> Unit,
) {
    if (pending.isEmpty()) {
        EmptyNote(stringResource(R.string.nm_profile_approvals_empty))
        return
    }
    SectionLabel(stringResource(R.string.nm_profile_pane_approvals))
    pending.forEach { ev ->
        Surface(
            color = MuseTones.surface,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = ev.summary.ifBlank { ev.tool },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (ev.purpose.isNotBlank()) {
                    Text(
                        text = ev.purpose,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onApprove(ev.id, ev.grantOptions.firstOrNull() ?: "once") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.nm_server_approval_allow_once))
                    }
                    OutlinedButton(
                        onClick = { onDeny(ev.id) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.nm_server_approval_deny))
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesMonitorPane(
    serverUrl: String,
    liveVncEnabled: Boolean,
) {
    val context = LocalContext.current
    val normalized = io.github.nanomuse.server.HermesServerConfig.normalizeUrl(serverUrl)
    val vncUrl = if (normalized.isNotBlank()) "$normalized/vnc" else ""
    SectionLabel("Live Browser")
    Surface(
        color = MuseTones.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.DesktopWindows,
                    contentDescription = null,
                    tint = MuseTones.action,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Hermes Live VNC",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (liveVncEnabled) "Display aktif di server" else "Live VNC tidak aktif di server",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (vncUrl.isNotBlank() && liveVncEnabled) {
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(vncUrl)))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Buka Live Browser")
                }
            }
        }
    }
}

@Composable
private fun HermesDailyPane(
    reminders: List<io.github.nanomuse.server.HermesReminderItem>,
    loading: Boolean,
) {
    when {
        loading && reminders.isEmpty() -> {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        reminders.isEmpty() -> EmptyNote(stringResource(R.string.nm_profile_daily_empty))
        else -> {
            SectionLabel(stringResource(R.string.nm_profile_pane_daily))
            reminders.forEach { r ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MuseTones.fill),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = r.name.ifBlank { r.text },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = listOfNotNull(
                            r.repeat.takeIf { it.isNotBlank() },
                            r.at.takeIf { it.isNotBlank() },
                            r.status.takeIf { !r.isActive },
                        ).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(meta, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesSoulMemoryPane(
    name: String,
    role: String,
    memories: List<io.github.nanomuse.server.HermesMemoryItem>,
    loading: Boolean,
) {
    SectionLabel(name)
    if (role.isNotBlank()) {
        Text(
            text = role,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    SectionLabel(stringResource(R.string.nm_profile_card_memory))
    when {
        loading && memories.isEmpty() -> {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        memories.isEmpty() -> EmptyNote("Belum ada memory tersimpan di Hermes.")
        else -> {
            memories.forEach { m ->
                Surface(
                    color = MuseTones.surface,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = m.content,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (m.source.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = m.source,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun parseHermesMillis(ts: String?): Long? {
    if (ts.isNullOrBlank()) return null
    return runCatching { java.time.Instant.parse(ts).toEpochMilli() }.getOrNull()
}

