package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.os.Handler
import android.os.Looper
import com.georgebuilds.tvhome.core.TargetId
import com.georgebuilds.tvhome.core.TvInputPort
import org.json.JSONArray
import java.io.File
import java.util.Locale

internal data class DiscoveredTvInput(
    val rawId: String,
    val typeCode: Int,
    val rawLabel: String,
    val intent: Intent,
    val owningPackageName: String?,
) {
    val key: String get() = TargetId.inputKey(rawId)
}

internal interface TvInputDataSource {
    fun readInputs(context: Context): List<DiscoveredTvInput>
    fun observe(context: Context, onChanged: () -> Unit): () -> Unit
}

internal object PlatformTvInputDataSource : TvInputDataSource {
    internal fun isSystemTvService(info: TvInputInfo): Boolean {
        val flags = info.serviceInfo?.applicationInfo?.flags ?: 0
        return (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    }

    internal fun buildLaunchIntent(rawId: String, passthrough: Boolean): Intent {
        val intent = if (passthrough) {
            Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(rawId))
        } else {
            Intent(Intent.ACTION_VIEW, TvContract.Channels.CONTENT_URI)
                .putExtra(TvInputInfo.EXTRA_INPUT_ID, rawId)
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }

    override fun readInputs(context: Context): List<DiscoveredTvInput> {
        val manager = context.getSystemService(TvInputManager::class.java) ?: return emptyList()
        val rawList = runCatching { manager.tvInputList }.getOrNull().orEmpty()
        val pm = context.packageManager
        val result = mutableListOf<DiscoveredTvInput>()
        for (info in rawList) {
            if (runCatching { info.isHidden(context) }.getOrDefault(false)) continue
            if (info.parentId != null) continue
            val passthrough = info.isPassthroughInput
            if (!passthrough && !(info.type == TvInputInfo.TYPE_TUNER && isSystemTvService(info))) continue
            val rawId = info.id ?: continue
            if (!TargetId.isInputId(TargetId.inputKey(rawId))) continue
            val intent = buildLaunchIntent(rawId, passthrough)
            if (runCatching { resolveDefaultActivity(pm, intent) }.getOrNull() == null) continue
            val label = runCatching { info.loadCustomLabel(context) }.getOrNull()
                ?.toString()?.trim()?.ifBlank { null }
                ?: runCatching { info.loadLabel(context) }.getOrNull()
                    ?.toString()?.trim()?.ifBlank { null }
                ?: TvInputPort.fallbackLabel(info.type)
            result += DiscoveredTvInput(
                rawId = rawId,
                typeCode = info.type,
                rawLabel = label,
                intent = intent,
                owningPackageName = info.serviceInfo?.packageName,
            )
        }
        return result
    }

    override fun observe(context: Context, onChanged: () -> Unit): () -> Unit {
        val manager = context.getSystemService(TvInputManager::class.java) ?: return {}
        val callback = object : TvInputManager.TvInputCallback() {
            override fun onInputAdded(inputId: String) = onChanged()
            override fun onInputRemoved(inputId: String) = onChanged()
            override fun onInputUpdated(inputId: String) = onChanged()
            override fun onTvInputInfoUpdated(inputInfo: TvInputInfo) = onChanged()
        }
        val registered = runCatching {
            manager.registerCallback(callback, Handler(Looper.getMainLooper()))
            true
        }.getOrDefault(false)
        if (!registered) return {}
        return { runCatching { manager.unregisterCallback(callback) } }
    }
}

internal object DebugTvInputFixture {
    const val FIXTURE_FILE = "debug-tv-inputs.json"
    const val FIXTURE_PACKAGE = "com.georgebuilds.tvhome.fixture"

    private fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    internal fun fixtureFile(context: Context): File? =
        if (isDebuggable(context)) File(context.filesDir, FIXTURE_FILE).takeIf(File::isFile) else null

    private fun parseType(value: String): Int = when (value.lowercase(Locale.ROOT)) {
        "hdmi" -> TvInputPort.TYPE_HDMI
        "tuner" -> TvInputPort.TYPE_TUNER
        "display_port", "displayport", "dp" -> TvInputPort.TYPE_DISPLAY_PORT
        "composite", "av" -> TvInputPort.TYPE_COMPOSITE
        "component" -> TvInputPort.TYPE_COMPONENT
        "scart" -> TvInputPort.TYPE_SCART
        "svideo", "s-video" -> TvInputPort.TYPE_SVIDEO
        "vga" -> TvInputPort.TYPE_VGA
        "dvi" -> TvInputPort.TYPE_DVI
        else -> TvInputPort.TYPE_OTHER
    }

    fun readInputs(context: Context): List<DiscoveredTvInput> {
        val file = fixtureFile(context) ?: return emptyList()
        val array = runCatching { JSONArray(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return emptyList()
        val pm = context.packageManager
        val result = mutableListOf<DiscoveredTvInput>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val rawId = obj.optString("id", "").trim()
            if (rawId.isEmpty() || !TargetId.isInputId(TargetId.inputKey(rawId))) continue
            val typeCode = parseType(obj.optString("type", "other"))
            val passthrough = obj.optBoolean("passthrough", typeCode != TvInputPort.TYPE_TUNER)
            val rawLabel = obj.optString("label", "").trim().ifBlank { TvInputPort.fallbackLabel(typeCode) }
            val intent = PlatformTvInputDataSource.buildLaunchIntent(rawId, passthrough)
                .setPackage(FIXTURE_PACKAGE)
            if (runCatching { resolveDefaultActivity(pm, intent) }.getOrNull() == null) continue
            result += DiscoveredTvInput(
                rawId = rawId,
                typeCode = typeCode,
                rawLabel = rawLabel,
                intent = intent,
                owningPackageName = FIXTURE_PACKAGE,
            )
        }
        return result
    }
}

internal object DefaultTvInputDataSource : TvInputDataSource {
    override fun readInputs(context: Context): List<DiscoveredTvInput> =
        if (DebugTvInputFixture.fixtureFile(context) != null) {
            DebugTvInputFixture.readInputs(context)
        } else {
            PlatformTvInputDataSource.readInputs(context)
        }

    override fun observe(context: Context, onChanged: () -> Unit): () -> Unit =
        PlatformTvInputDataSource.observe(context, onChanged)
}

internal fun defaultTvInputDataSource(@Suppress("UNUSED_PARAMETER") context: Context): TvInputDataSource =
    DefaultTvInputDataSource
