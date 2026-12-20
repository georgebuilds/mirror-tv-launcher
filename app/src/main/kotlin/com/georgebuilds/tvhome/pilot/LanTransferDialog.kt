package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.georgebuilds.tvhome.core.EditorModel
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.LanTransferAuth
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.QrCode
import com.georgebuilds.tvhome.core.SelectedLanAddress
import com.georgebuilds.tvhome.core.TransferPhase
import com.georgebuilds.tvhome.core.profilesync.SyncSeal
import java.io.IOException
import java.net.InetAddress
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executor

internal class LanTransferDialog(
    private val activity: Activity,
    private val appearance: HomeAppearance,
    private val enableDebugLoopbackBridge: Boolean,
    private val io: Executor,
    private val exportProfile: () -> ByteArray,
    private val parseProfile: (ByteArray) -> ProfileImport,
    private val editorModel: () -> EditorModel,
    /** [fromEditor] is true when the phone editor's **Review & send** posted it, not a file or `curl` upload. */
    private val onProfileReceived: (imported: ProfileImport, fromEditor: Boolean) -> Unit,
    private val onClosed: (handoff: Boolean) -> Unit,
    private val initialTab: String? = null,
    private val profileSyncHandler: ProfileSyncLanHandler? = null,
    private val onProfileSyncReceived: (PendingProfileSyncSave) -> Unit = { it.wipe() },
    private val uploadThumbnail: ((ByteArray) -> String)? = null,
    private val readThumbnail: ((String) -> ByteArray?)? = null,
) {
    private enum class UiState {
        STARTING,
        LISTENING,
        DOWNLOADED,
        VALIDATION_ERROR,
        EXPIRED,
        LOCKED,
        OFFLINE,
    }

    private data class ActionBinding(
        val viewId: Int,
        val card: LinearLayout,
        val inner: LinearLayout,
        val label: TextView,
        val sub: TextView?,
    )

    private val palette = HomePalette.of(appearance)
    private val webTokens = palette.toWebThemeTokens(appearance)
    private val random = SecureRandom()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
    internal val windowDialog: Dialog get() = dialog

    private lateinit var statusBar: View
    private lateinit var statusView: TextView
    private lateinit var qrView: QrCodeView
    private lateinit var emptyBox: LinearLayout
    private lateinit var emptyGlyph: TextView
    private lateinit var emptyCopy: TextView
    private lateinit var pillDot: View
    private lateinit var pillText: TextView
    private lateinit var titleView: TextView
    private lateinit var connectedHeadline: TextView
    private lateinit var connectedDetail: TextView
    private lateinit var infoContainer: LinearLayout
    private lateinit var actionsContainer: LinearLayout

    private val actionBindings = linkedMapOf<Int, ActionBinding>()
    private var focusedActionId: Int = R.id.lan_transfer_stop

    private var uiState: UiState = UiState.STARTING
    private var lastErrorReason: String = ""
    /** Phones that loaded the editor in this session. */
    private var editors: Int = 0
    /** The QR code and code were asked for again while a phone is connected. */
    private var showCode: Boolean = false
    private var interfaces: List<SelectedLanAddress> = emptyList()
    private var interfaceIndex: Int = 0
    private var activeServer: LanTransferServer? = null
    @Volatile private var sessionGen: Int = 0
    @Volatile private var dismissed: Boolean = false
    private var handoff: Boolean = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            val server = activeServer ?: return
            if (dismissed) return
            val now = System.currentTimeMillis()
            server.session.checkExpiry(now)
            when (server.session.phase()) {
                TransferPhase.LISTENING -> {
                    val remaining = server.session.remainingMs(now)
                    updateCountdownPill(remaining)
                    mainHandler.postDelayed(this, minOf(TICK_INTERVAL_MS, remaining.coerceAtLeast(1_000L)))
                }
                TransferPhase.LOCKED -> {
                    stopActiveServer()
                    transitionTo(UiState.LOCKED, focusId = R.id.lan_transfer_rotate)
                }
                TransferPhase.EXPIRED, TransferPhase.CLOSED -> {
                    stopActiveServer()
                    transitionTo(UiState.EXPIRED, focusId = R.id.lan_transfer_rotate)
                }
                TransferPhase.HANDOFF -> Unit
            }
        }
    }

    fun show() {
        buildContentView()
        dialog.setOnDismissListener {
            dismissed = true
            mainHandler.removeCallbacks(tickRunnable)
            sessionGen++
            stopActiveServer()
            onClosed(handoff)
        }
        dialog.show()
        dialog.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
        startSession(advanceInterface = false, preferredFocusId = R.id.lan_transfer_stop)
    }

    fun stopAndDismiss() {
        if (dismissed) return
        dismissed = true
        mainHandler.removeCallbacks(tickRunnable)
        sessionGen++
        stopActiveServer()
        if (dialog.isShowing) dialog.dismiss()
    }

    private fun dismissForHandoff(imported: ProfileImport, fromEditor: Boolean) {
        if (dismissed) return
        handoff = true
        dismissed = true
        mainHandler.removeCallbacks(tickRunnable)
        sessionGen++
        activeServer = null
        if (dialog.isShowing) dialog.dismiss()
        onProfileReceived(imported, fromEditor)
    }

    private fun dismissForSyncHandoff(pending: PendingProfileSyncSave) {
        if (dismissed) {
            pending.wipe()
            return
        }
        handoff = true
        dismissed = true
        mainHandler.removeCallbacks(tickRunnable)
        sessionGen++
        activeServer = null
        if (dialog.isShowing) dialog.dismiss()
        onProfileSyncReceived(pending)
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    private fun roundedDrawable(fill: Int, strokeWidthDp: Int, strokeColor: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        if (strokeWidthDp > 0) setStroke(dp(strokeWidthDp), strokeColor)
    }

    private fun circleDrawable(fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    private fun buildContentView() {
        val screen = activity.resources.displayMetrics
        val insetX = (screen.widthPixels * 0.05).toInt()
        val insetY = (screen.heightPixels * 0.05).toInt()

        titleView = TextView(activity).apply {
            text = activity.getString(R.string.lan_transfer_title)
            textSize = 30f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.text)
            isFocusable = false
        }

        statusBar = View(activity).apply {
            setBackgroundColor(palette.danger)
            visibility = View.GONE
        }
        statusView = TextView(activity).apply {
            id = R.id.lan_transfer_status
            text = activity.getString(R.string.lan_transfer_starting)
            textSize = 15f
            setTextColor(palette.secondaryText)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            isFocusable = false
        }
        val statusRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(statusBar, LinearLayout.LayoutParams(dp(4), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                marginEnd = dp(10)
            })
            addView(statusView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        // Left column: QR plate or terminal/offline state badge + countdown pill.
        qrView = QrCodeView(activity).apply {
            visibility = View.GONE
        }
        emptyGlyph = TextView(activity).apply {
            textSize = 34f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(palette.text)
            gravity = Gravity.CENTER
        }
        emptyCopy = TextView(activity).apply {
            textSize = 14f
            setTextColor(palette.secondaryText)
            gravity = Gravity.CENTER
        }
        emptyBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedDrawable(palette.art, strokeWidthDp = 1, strokeColor = palette.border, radiusDp = 12)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            addView(emptyGlyph)
            addView(emptyCopy, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) })
        }

        pillDot = View(activity).apply {
            background = circleDrawable(palette.secondaryText)
        }
        pillText = TextView(activity).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.text)
            isFocusable = false
        }
        val pillRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(palette.art, strokeWidthDp = 1, strokeColor = palette.border, radiusDp = 99)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            addView(pillDot, LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })
            addView(pillText)
        }

        connectedHeadline = TextView(activity).apply {
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.text)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        connectedDetail = TextView(activity).apply {
            textSize = 14f
            setTextColor(palette.secondaryText)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }

        val leftCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedDrawable(palette.surface, strokeWidthDp = 1, strokeColor = palette.border, radiusDp = 8)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            val squareSide = minOf((screen.heightPixels * 0.44).toInt(), (screen.widthPixels * 0.32).toInt())
            addView(qrView, LinearLayout.LayoutParams(squareSide, squareSide))
            addView(emptyBox, LinearLayout.LayoutParams(squareSide, squareSide))
            addView(pillRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) })
            for (view in listOf(connectedHeadline, connectedDetail)) {
                addView(view, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(14) })
            }
        }

        // Right column: address/code details + focusable D-pad actions.
        infoContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        actionsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val rightCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(palette.surface, strokeWidthDp = 1, strokeColor = palette.border, radiusDp = 8)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            addView(infoContainer, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ))
            addView(actionsContainer, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) })
        }

        val columns = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(leftCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(18)
            })
            addView(rightCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.35f))
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(insetX, insetY, insetX, insetY)
            addView(titleView)
            addView(statusRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
                bottomMargin = dp(14)
            })
            addView(columns, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ))
        }
        dialog.setContentView(root)
    }

    private fun startSession(advanceInterface: Boolean, preferredFocusId: Int) {
        mainHandler.removeCallbacks(tickRunnable)
        stopActiveServer()
        val generation = ++sessionGen
        uiState = UiState.STARTING
        editors = 0
        showCode = false
        titleView.setText(R.string.lan_transfer_title)
        connectedHeadline.visibility = View.GONE
        connectedDetail.visibility = View.GONE
        keepScreenOn(false)
        statusBar.visibility = View.GONE
        statusView.setTextColor(palette.secondaryText)
        statusView.setText(R.string.lan_transfer_starting)

        io.execute {
            val found = LanInterfaces.discover()
            if (found.isEmpty()) {
                activity.runOnUiThread {
                    if (dismissed || generation != sessionGen || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    interfaces = emptyList()
                    interfaceIndex = 0
                    transitionTo(UiState.OFFLINE, focusId = R.id.lan_transfer_rotate)
                }
                return@execute
            }

            val nextIndex = if (advanceInterface && found.size > 1) {
                (interfaceIndex + 1) % found.size
            } else {
                interfaceIndex.coerceIn(0, found.size - 1)
            }
            val chosen = found[nextIndex]
            val credentials = LanTransferAuth.generateCredentials(random::nextBytes)
            val created = try {
                val bindAddr = InetAddress.getByName(chosen.ipv4)
                var serverRef: LanTransferServer? = null
                val listener = object : LanTransferServer.Listener {
                    override fun onDownloaded(count: Int) {
                        activity.runOnUiThread {
                            if (dismissed || serverRef !== activeServer) return@runOnUiThread
                            transitionTo(UiState.DOWNLOADED, focusId = focusedActionId)
                        }
                    }

                    override fun onEditorsChanged(count: Int) {
                        activity.runOnUiThread {
                            if (dismissed || serverRef !== activeServer) return@runOnUiThread
                            editors = count
                            showCode = false
                            transitionTo(uiState, focusId = focusedActionId)
                        }
                    }

                    override fun onValidationError(reason: String) {
                        activity.runOnUiThread {
                            if (dismissed || serverRef !== activeServer) return@runOnUiThread
                            lastErrorReason = reason
                            transitionTo(UiState.VALIDATION_ERROR, focusId = focusedActionId)
                        }
                    }

                    override fun onProfileReceived(imported: ProfileImport, fromEditor: Boolean) {
                        activity.runOnUiThread {
                            if (dismissed || serverRef !== activeServer) return@runOnUiThread
                            dismissForHandoff(imported, fromEditor)
                        }
                    }

                    override fun onProfileSyncReceived(pending: PendingProfileSyncSave) {
                        activity.runOnUiThread {
                            if (dismissed || serverRef !== activeServer) {
                                pending.wipe()
                                return@runOnUiThread
                            }
                            dismissForSyncHandoff(pending)
                        }
                    }

                    override fun onLocked() {
                        activity.runOnUiThread {
                            if (dismissed || serverRef !== activeServer) return@runOnUiThread
                            activeServer = null
                            mainHandler.removeCallbacks(tickRunnable)
                            transitionTo(UiState.LOCKED, focusId = R.id.lan_transfer_rotate)
                        }
                    }

                    override fun onStopped() {
                        activity.runOnUiThread {
                            if (dismissed || serverRef !== activeServer) return@runOnUiThread
                            activeServer = null
                            mainHandler.removeCallbacks(tickRunnable)
                            if (uiState != UiState.LOCKED && uiState != UiState.EXPIRED) {
                                transitionTo(UiState.EXPIRED, focusId = R.id.lan_transfer_rotate)
                            }
                        }
                    }
                }
                val sealKey = SyncSeal.newKey(random)
                LanTransferServer(
                    bindAddress = bindAddr,
                    credentials = credentials,
                    webTokens = webTokens,
                    enableDebugLoopbackBridge = enableDebugLoopbackBridge,
                    exportProfile = exportProfile,
                    parseProfile = parseProfile,
                    editorModel = editorModel,
                    listener = listener,
                    sealKey = sealKey,
                    initialTab = initialTab,
                    profileSyncHandler = profileSyncHandler,
                    uploadThumbnail = uploadThumbnail,
                    readThumbnail = readThumbnail,
                ).also {
                    sealKey.fill(0)
                    serverRef = it
                }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }

            if (created == null) {
                activity.runOnUiThread {
                    if (dismissed || generation != sessionGen || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    interfaces = emptyList()
                    interfaceIndex = 0
                    transitionTo(UiState.OFFLINE, focusId = R.id.lan_transfer_rotate)
                }
                return@execute
            }

            val qrMatrix = QrCode.encodeByteModeM(created.qrUrl)
            activity.runOnUiThread {
                if (dismissed || generation != sessionGen || activity.isFinishing || activity.isDestroyed) {
                    closeServerAsync(created)
                    return@runOnUiThread
                }
                interfaces = found
                interfaceIndex = nextIndex
                activeServer = created
                // Accept requests only once the listener's events can reach this dialog.
                created.start()
                qrView.matrix = qrMatrix
                transitionTo(UiState.LISTENING, focusId = preferredFocusId)
                mainHandler.postDelayed(tickRunnable, TICK_INTERVAL_MS)
            }
        }
    }

    private fun stopActiveServer() {
        val current = activeServer ?: return
        activeServer = null
        closeServerAsync(current)
    }

    private fun closeServerAsync(server: LanTransferServer) {
        Thread({ server.close() }, "mirror-lan-close").apply { isDaemon = true }.start()
    }

    private fun keepScreenOn(enabled: Boolean) {
        val window = dialog.window ?: return
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun transitionTo(nextState: UiState, focusId: Int) {
        uiState = nextState
        val active = nextState == UiState.LISTENING || nextState == UiState.DOWNLOADED || nextState == UiState.VALIDATION_ERROR
        val connected = active && editors > 0
        val codeHidden = connected && !showCode
        // Ambient mode would stop the activity, and with it the session, while someone edits.
        keepScreenOn(connected)
        titleView.setText(if (connected) R.string.lan_transfer_title_connected else R.string.lan_transfer_title)

        val isError = nextState == UiState.VALIDATION_ERROR || nextState == UiState.LOCKED || nextState == UiState.OFFLINE
        statusBar.visibility = if (isError) View.VISIBLE else View.GONE
        statusView.setTextColor(if (isError) palette.text else palette.secondaryText)
        statusView.setTypeface(null, if (isError) Typeface.BOLD else Typeface.NORMAL)

        statusView.text = when (nextState) {
            UiState.STARTING -> activity.getString(R.string.lan_transfer_starting)
            UiState.LISTENING, UiState.DOWNLOADED -> activity.getString(
                when {
                    connected -> R.string.lan_transfer_connected
                    nextState == UiState.DOWNLOADED -> R.string.lan_transfer_downloaded
                    else -> R.string.lan_transfer_listening
                },
            )
            UiState.VALIDATION_ERROR -> activity.getString(R.string.lan_transfer_invalid, lastErrorReason)
            UiState.EXPIRED -> activity.getString(R.string.lan_transfer_expired)
            UiState.LOCKED -> activity.getString(R.string.lan_transfer_locked)
            UiState.OFFLINE -> activity.getString(R.string.lan_transfer_offline)
        }

        qrView.visibility = if (active && !codeHidden) View.VISIBLE else View.GONE
        emptyBox.visibility = if (active) View.GONE else View.VISIBLE
        connectedHeadline.visibility = if (codeHidden) View.VISIBLE else View.GONE
        connectedDetail.visibility = if (codeHidden) View.VISIBLE else View.GONE
        if (codeHidden) {
            connectedHeadline.setText(
                if (editors > 1) R.string.lan_transfer_connected_first else R.string.lan_transfer_connected_finish,
            )
            connectedDetail.setText(
                if (editors > 1) R.string.lan_transfer_connected_unknown else R.string.lan_transfer_connected_window,
            )
        }

        if (!active) {
            qrView.matrix = null
            when (nextState) {
                UiState.EXPIRED -> {
                    emptyGlyph.setText(R.string.lan_transfer_empty_expired_glyph)
                    emptyCopy.setText(R.string.lan_transfer_empty_expired_copy)
                    pillDot.background = circleDrawable(palette.secondaryText)
                    pillText.setText(R.string.lan_transfer_pill_closed)
                }
                UiState.LOCKED -> {
                    emptyGlyph.setText(R.string.lan_transfer_empty_locked_glyph)
                    emptyCopy.setText(R.string.lan_transfer_empty_locked_copy)
                    pillDot.background = circleDrawable(palette.danger)
                    pillText.setText(R.string.lan_transfer_pill_locked)
                }
                else -> {
                    emptyGlyph.setText(R.string.lan_transfer_empty_offline_glyph)
                    emptyCopy.setText(R.string.lan_transfer_empty_offline_copy)
                    pillDot.background = circleDrawable(palette.danger)
                    pillText.setText(R.string.lan_transfer_pill_offline)
                }
            }
        } else if (connected) {
            pillDot.background = circleDrawable(if (editors > 1) palette.warning else palette.success)
            pillText.text = activity.resources.getQuantityString(R.plurals.lan_transfer_pill_phones, editors, editors)
        } else {
            val dotColor = if (nextState == UiState.VALIDATION_ERROR) palette.warning else palette.success
            pillDot.background = circleDrawable(dotColor)
            val server = activeServer
            if (server != null) {
                updateCountdownPill(server.session.remainingMs(System.currentTimeMillis()))
            }
        }

        renderInfoColumn(active, codeHidden)
        renderActions(active, codeHidden, focusId)
    }

    private fun updateCountdownPill(remainingMs: Long) {
        // With a phone connected the pill counts phones instead.
        if (editors > 0) return
        val totalSeconds = ((remainingMs + 999L) / 1_000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val formatted = String.format(Locale.US, "%d:%02d", minutes, seconds)
        val nextText = when (uiState) {
            UiState.LISTENING -> activity.getString(R.string.lan_transfer_pill_listening, formatted)
            UiState.DOWNLOADED -> activity.getString(R.string.lan_transfer_pill_downloaded, formatted)
            UiState.VALIDATION_ERROR -> activity.getString(R.string.lan_transfer_pill_invalid, formatted)
            else -> return
        }
        if (pillText.text != nextText) {
            pillText.text = nextText
        }
    }

    private fun renderInfoColumn(active: Boolean, codeHidden: Boolean) {
        infoContainer.removeAllViews()
        if (codeHidden) {
            infoContainer.addView(bodyText(R.string.lan_transfer_connected_hidden, 14f))
        } else if (active) {
            val server = activeServer ?: return
            val selected = interfaces.getOrNull(interfaceIndex)
            val kindLabel = selected?.kind?.label ?: "Local network"
            val kicker = if (interfaces.size > 1) {
                val ifaceLabel = (selected?.interfaceName ?: "lan").uppercase(Locale.US)
                activity.getString(R.string.lan_transfer_address_kicker_multinet, kindLabel, ifaceLabel)
            } else {
                activity.getString(R.string.lan_transfer_address_kicker, kindLabel)
            }

            infoContainer.addView(kickerText(kicker))
            infoContainer.addView(TextView(activity).apply {
                id = R.id.lan_transfer_address
                text = server.localAddressUrl
                textSize = 20f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(palette.text)
                isFocusable = false
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            })

            infoContainer.addView(kickerText(activity.getString(R.string.lan_transfer_code_kicker)))
            infoContainer.addView(TextView(activity).apply {
                id = R.id.lan_transfer_code
                text = server.session.credentials.formattedCode
                textSize = 24f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                letterSpacing = 0.12f
                setTextColor(palette.text)
                background = roundedDrawable(palette.art, strokeWidthDp = 1, strokeColor = palette.border, radiusDp = 6)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                isFocusable = false
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            })

            val safetyRes = when (uiState) {
                UiState.DOWNLOADED -> R.string.lan_transfer_safety_downloaded
                UiState.VALIDATION_ERROR -> R.string.lan_transfer_safety_invalid
                else -> R.string.lan_transfer_safety_listening
            }
            infoContainer.addView(bodyText(safetyRes, 14f))
        } else if (uiState == UiState.EXPIRED) {
            infoContainer.addView(bodyText(R.string.lan_transfer_body_expired, 15f))
        } else {
            val (kickerRes, bodyRes) = if (uiState == UiState.LOCKED) {
                R.string.lan_transfer_kicker_locked to R.string.lan_transfer_body_locked
            } else {
                R.string.lan_transfer_kicker_offline to R.string.lan_transfer_body_offline
            }
            infoContainer.addView(kickerText(activity.getString(kickerRes)))
            infoContainer.addView(bodyText(bodyRes, 15f), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) })
        }
    }

    private fun bodyText(textRes: Int, sizeSp: Float): TextView = TextView(activity).apply {
        setText(textRes)
        textSize = sizeSp
        setTextColor(palette.secondaryText)
        isFocusable = false
    }

    private fun kickerText(label: String): TextView = TextView(activity).apply {
        text = label
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        setTextColor(palette.secondaryText)
        isFocusable = false
    }

    private fun renderActions(active: Boolean, codeHidden: Boolean, focusId: Int) {
        actionsContainer.removeAllViews()
        actionBindings.clear()
        if (active) {
            addActionButton(
                viewId = R.id.lan_transfer_stop,
                label = activity.getString(R.string.lan_transfer_action_stop),
                subtitle = activity.getString(R.string.lan_transfer_action_back_hint),
                onActivate = ::stopAndDismiss,
            )
            if (codeHidden) {
                addActionButton(
                    viewId = R.id.lan_transfer_show_code,
                    label = activity.getString(R.string.lan_transfer_action_show_code),
                    subtitle = null,
                    onActivate = {
                        showCode = true
                        transitionTo(uiState, focusId = R.id.lan_transfer_stop)
                    },
                )
            }
            addActionButton(
                viewId = R.id.lan_transfer_rotate,
                label = activity.getString(R.string.lan_transfer_action_rotate),
                subtitle = activity.getString(
                    if (editors > 0) R.string.lan_transfer_action_rotate_ends else R.string.lan_transfer_action_rotate_hint,
                ),
                onActivate = { startSession(advanceInterface = false, preferredFocusId = R.id.lan_transfer_rotate) },
            )
            if (!codeHidden && interfaces.size > 1) {
                val next = interfaces[(interfaceIndex + 1) % interfaces.size]
                addActionButton(
                    viewId = R.id.lan_transfer_switch_net,
                    label = activity.getString(R.string.lan_transfer_action_switch_net),
                    subtitle = "${next.interfaceName} · ${next.ipv4}",
                    onActivate = { startSession(advanceInterface = true, preferredFocusId = R.id.lan_transfer_switch_net) },
                )
            }
        } else if (uiState == UiState.OFFLINE) {
            addActionButton(
                viewId = R.id.lan_transfer_rotate,
                label = activity.getString(R.string.lan_transfer_action_retry),
                subtitle = activity.getString(R.string.lan_transfer_action_retry_hint),
                onActivate = { startSession(advanceInterface = false, preferredFocusId = R.id.lan_transfer_stop) },
            )
            addActionButton(
                viewId = R.id.lan_transfer_stop,
                label = activity.getString(R.string.lan_transfer_action_close),
                subtitle = activity.getString(R.string.lan_transfer_action_back_hint),
                onActivate = ::stopAndDismiss,
            )
        } else {
            addActionButton(
                viewId = R.id.lan_transfer_rotate,
                label = activity.getString(R.string.lan_transfer_action_restart),
                subtitle = activity.getString(R.string.lan_transfer_action_restart_hint),
                onActivate = { startSession(advanceInterface = false, preferredFocusId = R.id.lan_transfer_stop) },
            )
            addActionButton(
                viewId = R.id.lan_transfer_stop,
                label = activity.getString(R.string.lan_transfer_action_close),
                subtitle = activity.getString(R.string.lan_transfer_action_back_hint),
                onActivate = ::stopAndDismiss,
            )
        }

        focusedActionId = if (focusId in actionBindings) focusId else actionBindings.keys.first()
        decorateActions()
        actionBindings[focusedActionId]?.card?.requestFocus()
    }

    private fun addActionButton(
        viewId: Int,
        label: String,
        subtitle: String?,
        onActivate: () -> Unit,
    ) {
        val labelView = TextView(activity).apply {
            text = label
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val subView = subtitle?.let { sub ->
            TextView(activity).apply {
                text = sub
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        }
        val inner = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (subView != null) {
                addView(subView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(10) })
            }
        }
        val card = LinearLayout(activity).apply {
            id = viewId
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = if (subtitle != null) "$label ($subtitle)" else label
            addView(inner, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    focusedActionId = viewId
                    decorateActions()
                }
            }
            setOnClickListener {
                requestFocus()
                onActivate()
            }
        }
        actionBindings[viewId] = ActionBinding(viewId, card, inner, labelView, subView)
        actionsContainer.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) })
    }

    private fun decorateActions() {
        actionBindings.forEach { (id, binding) ->
            val selected = id == focusedActionId
            binding.label.isSelected = selected
            binding.card.background = if (selected) {
                roundedDrawable(palette.surface, strokeWidthDp = 3, strokeColor = palette.ring, radiusDp = 8)
            } else {
                roundedDrawable(palette.surface, strokeWidthDp = 1, strokeColor = palette.border, radiusDp = 8)
            }
            binding.inner.background = if (selected) {
                roundedDrawable(palette.ring, strokeWidthDp = 0, strokeColor = Color.TRANSPARENT, radiusDp = 5)
            } else {
                null
            }
            binding.label.setTextColor(if (selected) palette.accentText else palette.text)
            binding.sub?.setTextColor(if (selected) palette.accentText else palette.secondaryText)
        }
    }

    companion object {
        private const val TICK_INTERVAL_MS = 5_000L
    }
}
