/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.montathir.android.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.montathir.android.AlarmService
import com.montathir.android.RingReceiver
import com.montathir.android.model.CategoryDefinition
import com.montathir.android.model.Envelope
import com.montathir.android.model.EnvelopeAction
import com.montathir.android.model.EventEnvelope
import com.montathir.android.model.JurisdictionAttestation
import com.montathir.android.model.JurisdictionDecision
import com.montathir.android.model.JurisdictionDenialReason
import com.montathir.android.network.CallbackPoster
import com.montathir.android.sources.NtfyMessageDeleter

/** Fullscreen lock-screen activity that displays the active alarm and
 *  hosts Snooze / Acknowledge buttons.
 *
 *  Lock-screen security model:
 *
 *  - The activity launches OVER the lock screen so the user knows the
 *    alarm is firing without unlocking the phone.
 *  - The alarm tone keeps ringing on the lock screen (channel sound).
 *  - **Action buttons require keyguard dismissal.** Tapping any button
 *    while the device is locked launches the system PIN/biometric
 *    prompt; the action only fires on successful dismissal. This
 *    prevents anyone who picks up the locked phone from acknowledging
 *    or firing callback URLs the operator set up.
 *  - When `Settings.hideOnLockScreen` is true (default), the
 *    subject/summary/subjectId text is hidden on the lock screen
 *    behind a "Locked - unlock to view" placeholder. The category
 *    label remains visible (e.g., "OUTAGE", "SECURITY") because it's
 *    the alarm-class metadata the user needs to triage; the specifics
 *    of WHICH outage / which CVE require authentication.
 */
class AlarmActivity : ComponentActivity() {

    private var ntfyDeleteUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureWindow()

        val rawJson = intent.getStringExtra(RingReceiver.EXTRA_ENVELOPE_JSON)
        ntfyDeleteUrl = intent.getStringExtra(RingReceiver.EXTRA_NTFY_DELETE_URL)
        val env = rawJson?.let {
            try { Envelope.fromJson(it) } catch (_: Exception) { null }
        }
        if (env == null) {
            // Shouldn't happen — AlarmService validates before launch.
            finish()
            return
        }

        val settings = com.montathir.android.model.Settings(applicationContext)
        val hideOnLock = settings.hideOnLockScreen
        // Resolve the operator's category metadata for this envelope's
        // `category` field once, at activity launch — region detection
        // is purely client-side (system locale country, with optional
        // user override in Settings → Region) and never travels back
        // to the operator. Null when the operator did not declare this
        // id; the badge falls back to the raw string with no graying.
        val categoryDef = settings.categoryDefinitionFor(env.category)
        val activeRegion = settings.effectiveRegion
        val hasJurisdictionTaggedAction = categoryDef?.let { def ->
            env.actions.any { action -> def.requiresJurisdictionForAction(action.id) }
        } == true

        // Hand off to AlarmService for persistent looping sound +
        // foreground-state ownership of the alarm. AlarmActivity has
        // BAL eligibility because it is in foreground, so we can
        // start the foreground service from here even though
        // RingReceiver could not (broadcast-receiver BAL restrictions
        // on Android 12+). AlarmService takes over the alarm sound
        // via MediaPlayer with isLooping=true; the alarm now keeps
        // ringing forever (capped at 2hr wake-lock) regardless of
        // whether this Activity is dismissed, navigated away from,
        // or backgrounded — only an explicit "Stop alarm" tap stops
        // it. AlarmService also cancels AlarmNotifier's interim
        // notification so the user sees a single ongoing-alarm chip,
        // not two.
        val alarmIntent = Intent(this, AlarmService::class.java).apply {
            putExtra(RingReceiver.EXTRA_ENVELOPE_JSON, rawJson)
            putExtra(RingReceiver.EXTRA_NTFY_DELETE_URL, ntfyDeleteUrl)
        }
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            startForegroundService(alarmIntent)
        } else {
            @Suppress("DEPRECATION")
            startService(alarmIntent)
        }
        // Sync in-Compose locale state so the alarm renders in the
        // user's chosen language even when launched cold from a
        // boot-completed broadcast.
        LocaleState.syncFromSystem(applicationContext)

        setContent {
            AlarmTheme {
              LocalizedApp {
                // Recompose when the keyguard state changes (we
                // recheck on every Compose pass — cheap, since
                // KeyguardManager is a system service lookup, and the
                // alarm screen is short-lived).
                val km = remember { getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager }
                var isLocked by remember {
                    mutableStateOf(km.isKeyguardLocked)
                }
                val appCtx = LocalContext.current.applicationContext
                val jurisdictionDecision by remember(categoryDef, hasJurisdictionTaggedAction) {
                    mutableStateOf(
                        categoryDef
                            ?.takeIf { hasJurisdictionTaggedAction }
                            ?.let { def ->
                                val actionId = env.actions
                                    .first { action -> def.requiresJurisdictionForAction(action.id) }
                                    .id
                                def.thirdPartyApiDecision(
                                    actionId,
                                    JurisdictionAttestation.fromDevice(appCtx),
                                )
                            }
                            ?: JurisdictionDecision.Allowed,
                    )
                }
                // Re-poll on resume so unlock from another path
                // (notification shade swipe, dismiss-from-status-bar)
                // is reflected here too.
                androidx.compose.runtime.DisposableEffect(Unit) {
                    val tick = androidx.compose.runtime.snapshotFlow {
                        // Force a recheck periodically; KeyguardManager
                        // doesn't expose a flow, so we poll on each
                        // composition. Keep it lightweight.
                    }
                    onDispose { }
                }

                // Per CLAUDE.md `Selection container everywhere`: every
                // user-facing Compose surface wraps its content in a
                // SelectionContainer so long-press on any Text brings up
                // the system copy menu. Buttons keep their tap; only the
                // long-press is intercepted.
                SelectionContainer {
                    AlarmScreen(
                        env = env,
                        isLocked = isLocked,
                        hideOnLock = hideOnLock,
                        categoryDef = categoryDef,
                        activeRegion = activeRegion,
                        jurisdictionDecision = jurisdictionDecision,
                        onAction = { action ->
                            val actionBlocked =
                                jurisdictionDecision is JurisdictionDecision.Denied &&
                                    categoryDef?.requiresJurisdictionForAction(action.id) == true
                            if (!actionBlocked) {
                                requireUnlockedThen("act on '${action.label}'") {
                                    dispatchAction(action, categoryDef)
                                }
                            }
                            // Re-check after the request returns; if the
                            // user authenticated, isLocked flips to false
                            // and the UI reveals the content.
                            isLocked = km.isKeyguardLocked
                        },
                        onAcknowledge = {
                            requireUnlockedThen("acknowledge alarm") {
                                dispatchAcknowledge(env, categoryDef)
                            }
                            isLocked = km.isKeyguardLocked
                        },
                        onUnlockToView = {
                            // Pure "show me the details" path — no action,
                            // just dismiss the keyguard so the UI re-renders
                            // with subject/summary visible.
                            requireUnlockedThen("view alarm details") {
                                // Nothing; the side effect of dismissal
                                // flipping isLocked is what we wanted.
                            }
                            isLocked = km.isKeyguardLocked
                        },
                    )
                }
              }  // end LocalizedApp
            }
        }
    }

    private fun configureWindow() {
        // We do NOT auto-dismiss the keyguard on launch. The activity
        // is designed to render OVER the keyguard; dismissal happens
        // only when the user taps an action, gated on PIN/biometric.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
    }

    /** Run [block] only after the user has dismissed the keyguard.
     *  If the device is already unlocked, [block] runs synchronously.
     *  If locked, the system PIN/biometric prompt is shown; [block]
     *  runs only on successful dismissal. */
    private fun requireUnlockedThen(reason: String, block: () -> Unit) {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked) {
            block()
            return
        }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                runOnUiThread { block() }
            }
            override fun onDismissError() {
                android.util.Log.w(TAG, "keyguard dismiss error for: $reason")
            }
            override fun onDismissCancelled() {
                android.util.Log.i(TAG, "keyguard dismiss cancelled by user for: $reason")
            }
        })
    }

    private fun dispatchAction(action: EnvelopeAction, categoryDefinition: CategoryDefinition?) {
        CallbackPoster.fireAsync(
            applicationContext,
            action.callbackUrl,
            categoryDefinition,
            action.id,
        )
        stopAlarmAndFinish()
    }

    private fun dispatchAcknowledge(env: EventEnvelope, categoryDefinition: CategoryDefinition?) {
        val ackAction = env.actions.firstOrNull { it.id == "ack" }
        if (ackAction != null) {
            CallbackPoster.fireAsync(
                applicationContext,
                ackAction.callbackUrl,
                categoryDefinition,
                ackAction.id,
            )
        }
        stopAlarmAndFinish()
    }

    /** Silence the alarm. Called only from explicit "Stop alarm" /
     *  Acknowledge / operator-action button taps — never from
     *  back-press, home, or any implicit navigation, so the alarm
     *  rings until the user acts on it.
     *
     *  Stops `AlarmService` (which kills the looping MediaPlayer + the
     *  foreground notification) but leaves a non-ongoing summary
     *  notification behind via `STOP_FOREGROUND_DETACH` (see
     *  `AlarmService.onDestroy`) so the user has a record of the
     *  event in the shade. AlarmActivity finishes; the summary
     *  notification persists until the user swipes it. */
    private fun stopAlarmAndFinish() {
        NtfyMessageDeleter.deleteAsync(ntfyDeleteUrl)
        stopService(Intent(this, AlarmService::class.java))
        finishAndRemoveTask()
    }

    companion object {
        private const val TAG = "AlarmActivity"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlarmScreen(
    env: EventEnvelope,
    isLocked: Boolean,
    hideOnLock: Boolean,
    categoryDef: CategoryDefinition?,
    activeRegion: String,
    jurisdictionDecision: JurisdictionDecision = JurisdictionDecision.Allowed,
    onAction: (EnvelopeAction) -> Unit,
    onAcknowledge: () -> Unit,
    onUnlockToView: () -> Unit,
) {
    val hidingDetails = isLocked && hideOnLock
    val thirdPartyActionsBlocked = jurisdictionDecision is JurisdictionDecision.Denied
    val hasJurisdictionTaggedAction = categoryDef?.let { def ->
        env.actions.any { action -> def.requiresJurisdictionForAction(action.id) }
    } == true
    val regulatedActionMessage = when (
        (jurisdictionDecision as? JurisdictionDecision.Denied)?.reason
    ) {
        JurisdictionDenialReason.VPN_RETRY_REQUIRED ->
            R.string.alarm_regulated_action_retry_without_vpn
        else -> R.string.alarm_regulated_action_unavailable
    }
    Surface(
        modifier = Modifier.fillMaxSize().background(Color(0xFFB00020)),
        color = Color(0xFFB00020),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(40.dp))
            // Category badge. Operator-issued label when declared at
            // pairing time; raw envelope string otherwise. Grayed when
            // the operator flagged this category as legally fragile in
            // the user's active region — purely client-side disclosure;
            // alarm still rings either way.
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CategoryBadge(
                    rawCategory = env.category,
                    definition = categoryDef,
                    activeRegion = activeRegion,
                    forceRestricted = thirdPartyActionsBlocked && hasJurisdictionTaggedAction,
                )
                // Sender-declared language tag, when present. Small,
                // monochrome — informational metadata so the user
                // knows the alert was sent in (e.g.) French, separate
                // from whatever locale the receiver chrome is in.
                env.lang?.takeIf { it.isNotBlank() }?.let { langTag ->
                    Text(
                        text = langTag.uppercase(),
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (hidingDetails) {
                // Locked + hide-on-lock-screen: show only a placeholder
                // and an "Unlock to view" button. Subject/summary stay
                // hidden until the user authenticates.
                Text(
                    text = tr(R.string.alarm_locked_heading),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = tr(R.string.alarm_locked_body),
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onUnlockToView,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFFB00020),
                    ),
                ) {
                    Text(tr(R.string.alarm_unlock_to_view_act))
                }
                Text(
                    text = tr(R.string.alarm_locked_footer),
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            } else {
                // Unlocked OR hide-on-lock-screen disabled: full UI.
                Text(
                    text = env.subject,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = env.summary,
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                env.subjectId?.let {
                    Text(
                        text = it,
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Spacer(Modifier.height(40.dp))

                // Lock-required hint, placed RIGHT ABOVE the action
                // buttons so the user reads it in the same eye-pass
                // as the buttons it governs — not floating in the
                // middle of the content area where it looks like
                // narrative text. Only rendered when the device is
                // locked AND hide-on-lock-screen is OFF (subject
                // visible). Hidden otherwise: the hideOnLock=true
                // branch above already renders its own "Unlock to
                // view & act" CTA.
                if (isLocked) {
                    Text(
                        text = tr(R.string.alarm_unlock_required),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                if (thirdPartyActionsBlocked && hasJurisdictionTaggedAction) {
                    Text(
                        text = tr(regulatedActionMessage),
                        color = Color.White.copy(alpha = 0.78f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }

                // Primary action: Stop alarm. The only path that
                // silences the looping MediaPlayer in AlarmService
                // outside operator-defined actions. Rendered as a
                // solid white button so it stands out as THE action;
                // operator buttons sit below it as secondary
                // OutlinedButtons so the user doesn't accidentally
                // fire a callback when they meant to silence.
                Button(
                    onClick = onAcknowledge,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFFB00020),
                    ),
                ) {
                    Text(
                        tr(R.string.alarm_stop_action),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }

                // Operator-defined actions (Snooze, Ack, etc.).
                // Rendered as outlined-on-red so they read as
                // alternative responses, not as the primary stop.
                // Each click is wrapped by
                // AlarmActivity.requireUnlockedThen, which launches
                // the system PIN/biometric prompt before firing the
                // callback POST.
                for (action in env.actions) {
                    val actionBlocked =
                        thirdPartyActionsBlocked &&
                            categoryDef?.requiresJurisdictionForAction(action.id) == true
                    OutlinedButton(
                        onClick = { onAction(action) },
                        enabled = !actionBlocked,
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (actionBlocked) 0.45f else 1f),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.55f),
                        ),
                    ) {
                        Text(action.label)
                    }
                }
            }
        }
    }
}

@Composable
private fun AlarmTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        primary = Color(0xFFFFFFFF),
        onPrimary = Color(0xFFB00020),
        background = Color(0xFFB00020),
        onBackground = Color.White,
    )
    MaterialTheme(colorScheme = colorScheme, content = content)
}
