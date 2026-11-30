package io.github.nanomuse.hub

import android.content.Context

/**
 * Where this phone's chat turns run. `LOCAL` keeps the agent on the phone, as before;
 * `SERVER` hands every turn to another device of the account (a computer running the
 * runtime, the same one the web console drives), so nothing but the conversation runs here.
 *
 * The pick is a preference, not a hub feature: [Hub.others] is where the devices come from,
 * and [ChatViewModel's send path](com.openminis.app.ui.chat.ChatViewModel) asks [preferred]
 * before it starts a local turn. A device named here that is offline is reported to the
 * person rather than silently running the turn on the phone.
 */
object ServerMode {
    enum class Mode { LOCAL, SERVER }

    private const val PREFS = "nanomuse"
    private const val KEY_MODE = "chat.mode"
    private const val KEY_DEVICE = "chat.server_device"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context): Mode =
        if (prefs(context).getString(KEY_MODE, Mode.LOCAL.name) == Mode.SERVER.name) Mode.SERVER else Mode.LOCAL

    fun setMode(context: Context, mode: Mode) = prefs(context).edit().putString(KEY_MODE, mode.name).apply()

    /** The device the person picked, or empty for "whichever computer of the account is online". */
    fun serverDeviceId(context: Context): String = prefs(context).getString(KEY_DEVICE, "").orEmpty()

    fun setServerDeviceId(context: Context, id: String) =
        prefs(context).edit().putString(KEY_DEVICE, id.trim()).apply()

    /** The devices that can run a turn for this one, in the order they are shown. */
    fun candidates(devices: List<Device>): List<Device> = devices.filter { "task" in it.actions }

    /**
     * The device a turn goes to in [Mode.SERVER], or null in [Mode.LOCAL] and when the account
     * has no other device that could take it. A picked device is returned whether or not it is
     * online, so the caller can say it is offline instead of quietly going local.
     */
    fun preferred(context: Context, devices: List<Device>): Device? {
        if (mode(context) != Mode.SERVER) return null
        val able = candidates(devices)
        if (able.isEmpty()) return null
        val picked = serverDeviceId(context)
        if (picked.isNotBlank()) {
            able.firstOrNull { it.id == picked }?.let { return it }
        }
        return able.filter { it.online }.let { online ->
            online.firstOrNull { it.isComputer } ?: online.firstOrNull()
        }
    }
}
