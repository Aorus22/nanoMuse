package io.github.nanomuse.server

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.util.EncryptedPrefsFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Persistent configuration for direct connection to a self-hosted nanoMuse / Hermes backend
 * (`nanoMuse/nanomuse/server/api.py`).
 *
 * The server URL and mode flag live in `nanomuse` SharedPreferences; the bearer credential is
 * stored exclusively in [EncryptedPrefsFactory] and is never logged or placed in URL query strings.
 */
object HermesServerConfig {
    private const val PREFS_NAME = "nanomuse"
    private const val VAULT_NAME = "nanomuse_server_vault"

    private const val FIELD_ENABLED = "direct_server.enabled"
    private const val FIELD_URL = "direct_server.url"
    private const val FIELD_ENGINE = "direct_server.engine"
    private const val FIELD_FEATURES = "direct_server.features"
    private const val FIELD_CRED = "direct_server.cred"

    data class Snapshot(
        val enabled: Boolean = false,
        val serverUrl: String = "",
        val hasToken: Boolean = false,
        val engine: HermesEngine = HermesEngine.NATIVE,
        val features: HermesFeatures = HermesFeatures(),
    ) {
        val isConfigured: Boolean get() = enabled && serverUrl.isNotBlank()
    }

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    @Volatile private var initialized = false
    @Volatile private var cachedVault: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun vault(context: Context): SharedPreferences {
        cachedVault?.let { return it }
        return synchronized(this) {
            cachedVault ?: EncryptedPrefsFactory.safeCreate(context.applicationContext, VAULT_NAME)
                .also { cachedVault = it }
        }
    }

    fun refresh(context: Context): Snapshot {
        val p = prefs(context)
        val v = vault(context)
        val snap = Snapshot(
            enabled = p.getBoolean(FIELD_ENABLED, false),
            serverUrl = normalizeUrl(p.getString(FIELD_URL, "").orEmpty()),
            hasToken = v.getString(FIELD_CRED, "").orEmpty().isNotBlank(),
            engine = HermesEngine.from(p.getString(FIELD_ENGINE, HermesEngine.NATIVE.wire)),
            features = parseFeatures(p.getString(FIELD_FEATURES, "").orEmpty()),
        )
        initialized = true
        _snapshot.value = snap
        return snap
    }

    fun current(context: Context): Snapshot =
        if (initialized) _snapshot.value else refresh(context)

    fun isEnabled(context: Context): Boolean = current(context).enabled

    fun serverUrl(context: Context): String = current(context).serverUrl

    fun token(context: Context): String = vault(context).getString(FIELD_CRED, "").orEmpty().trim()

    fun save(
        context: Context,
        enabled: Boolean,
        serverUrl: String,
        token: String? = null,
    ): Snapshot {
        val normalized = normalizeUrl(serverUrl)
        prefs(context).edit()
            .putBoolean(FIELD_ENABLED, enabled)
            .putString(FIELD_URL, normalized)
            .apply()
        if (token != null) {
            val trimmed = token.trim()
            val editor = vault(context).edit()
            if (trimmed.isEmpty()) editor.remove(FIELD_CRED) else editor.putString(FIELD_CRED, trimmed)
            editor.apply()
        }
        return refresh(context)
    }

    fun clearToken(context: Context): Snapshot {
        vault(context).edit().remove(FIELD_CRED).apply()
        return refresh(context)
    }

    fun disconnect(context: Context): Snapshot {
        prefs(context).edit()
            .putBoolean(FIELD_ENABLED, false)
            .remove(FIELD_ENGINE)
            .remove(FIELD_FEATURES)
            .apply()
        vault(context).edit().remove(FIELD_CRED).apply()
        return refresh(context)
    }

    fun updateRuntimeCapabilities(
        context: Context,
        engine: HermesEngine,
        features: HermesFeatures,
    ) {
        val json = JSONObject()
            .put("cloud", features.cloud)
            .put("sync", features.sync)
            .put("devices", features.devices)
            .put("contacts", features.contacts)
            .put("calendar", features.calendar)
            .put("avatar_studio", features.avatarStudio)
            .put("ideas", features.ideas)
            .put("live_vnc", features.liveVnc)
        prefs(context).edit()
            .putString(FIELD_ENGINE, engine.wire)
            .putString(FIELD_FEATURES, json.toString())
            .apply()
        refresh(context)
    }

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
        return withScheme.trimEnd('/')
    }

    fun wsUrl(serverUrl: String): String {
        val base = normalizeUrl(serverUrl)
        if (base.isEmpty()) return ""
        val wsBase = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring(8)
            base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring(7)
            else -> "wss://$base"
        }
        return "$wsBase/ws"
    }

    private fun parseFeatures(raw: String): HermesFeatures {
        if (raw.isBlank()) return HermesFeatures()
        return runCatching { HermesFeatures.fromJson(JSONObject(raw)) }.getOrDefault(HermesFeatures())
    }
}
