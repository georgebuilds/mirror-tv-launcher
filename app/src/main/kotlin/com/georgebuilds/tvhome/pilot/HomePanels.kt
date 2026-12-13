package com.georgebuilds.tvhome.pilot

import android.os.Handler
import android.os.Looper
import com.georgebuilds.tvhome.core.HookPanel
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class PanelContent(val items: List<PanelItem>, val saved: Long, val stale: Boolean)

/** One session per resumed Home and committed profile revision. */
internal class HomePanels(
    val scope: LayoutStore.PanelScope,
    private val store: LayoutStore,
    private val render: (HookPanel, PanelContent?) -> Unit,
) {
    companion object {
        const val MAX_AGE_MS = 30 * 60_000L
        private val client by lazy {
            OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(5, TimeUnit.SECONDS).build()
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private val workers = ScheduledThreadPoolExecutor(scope.profile.panels.size)
    private val calls = mutableSetOf<Call>()
    private val expirations = mutableMapOf<String, Runnable>()
    @Volatile private var closed = false

    fun start() {
        for (panel in scope.profile.panels) workers.scheduleWithFixedDelay({
            if (!closed) refresh(panel)
        }, 0, panel.refreshSeconds.toLong(), TimeUnit.SECONDS)
    }

    private fun publish(panel: HookPanel, content: PanelContent?) = ui.post {
        if (closed) return@post
        expirations.remove(panel.id)?.let(ui::removeCallbacks)
        val age = content?.let { System.currentTimeMillis() - it.saved }
        if (age == null || age !in 0 until MAX_AGE_MS) {
            render(panel, null)
        } else {
            render(panel, content)
            val expire = Runnable { render(panel, null) }
            expirations[panel.id] = expire
            ui.postDelayed(expire, MAX_AGE_MS - age)
        }
    }

    private fun refresh(panel: HookPanel) {
        val cached = runCatching {
            store.cached(scope, panel.id)?.takeIf { System.currentTimeMillis() - it.saved in 0 until MAX_AGE_MS }?.let {
                PanelContent(PanelJson.feed(panel.template, it.json.toByteArray()), it.saved, true)
            }
        }.getOrNull()
        if (cached != null) publish(panel, cached)
        val result = runCatching {
            val request = Request.Builder().url(PanelJson.source(panel.source)).get().build()
            val call = client.newCall(request)
            synchronized(calls) {
                if (closed) return
                calls.add(call)
            }
            val bytes = try {
                call.execute().use { response ->
                    require(response.code == 200)
                    val body = response.body
                    require(body.contentLength() <= PanelJson.MAX_BYTES)
                    val input = body.source()
                    require(!input.request(PanelJson.MAX_BYTES + 1L))
                    input.readByteArray()
                }
            } finally {
                synchronized(calls) { calls.remove(call) }
            }
            val content = PanelContent(PanelJson.feed(panel.template, bytes), System.currentTimeMillis(), false)
            if (!closed) store.cache(scope, panel.id, LayoutStore.CachedFeed(content.saved, bytes.toString(Charsets.UTF_8)))
            content
        }
        publish(panel, result.getOrNull() ?: cached)
    }

    fun close() {
        synchronized(calls) {
            closed = true
            calls.forEach(Call::cancel)
        }
        ui.removeCallbacksAndMessages(null)
        workers.shutdownNow()
    }
}
