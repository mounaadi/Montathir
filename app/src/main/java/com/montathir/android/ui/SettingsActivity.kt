/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.ui

import android.os.Bundle
import androidx.annotation.StringRes
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.montathir.android.R
import com.montathir.android.model.Settings

/** Settings + pairing entry point.
 *
 * Operator pairs this device by scanning a QR code or importing a
 * pairing file through Android's document picker. The pairing data is
 * consumed once and is not persisted as an imported file. */
class SettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(applicationContext)
        // First-launch gate: if the user hasn't picked a license yet,
        // route them to the welcome screen before showing settings.
        if (!settings.isLicenseDeclared) {
            startActivity(android.content.Intent(this, WelcomeActivity::class.java))
            finish()
            return
        }
        // Sync the in-Compose locale state from the system so the
        // first render uses the locale Android persisted last.
        LocaleState.syncFromSystem(applicationContext)
        // Belt-and-braces auto-start of the in-app direct-HTTP ntfy
        // subscriber. The service is also started on pair-success
        // and boot; this catches the case of an app upgrade
        // (subscriber wasn't in the prior install) on an
        // already-paired device.
        com.montathir.android.sources.NtfyHttpSubscriber.ensureRunning(applicationContext)
        setContent {
            com.montathir.android.ui.theme.MontathirTheme {
                LocalizedApp {
                    SettingsScreen(settings)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(settings: Settings) {
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var paired by remember { mutableStateOf(settings.isPaired) }
    var label by remember { mutableStateOf(settings.pairingLabel ?: "") }
    var url by remember { mutableStateOf(settings.pushUrl ?: "") }

    Scaffold(
        topBar = { TopAppBar(title = { Text(tr(R.string.app_name)) }) },
    ) { padding ->
      // Wrap the whole settings list in a SelectionContainer so the
      // user can long-press any visible string (push URL, endpoint,
      // pairing label, descriptions) to bring up the system copy
      // menu. Compose Text is non-selectable by default; without
      // this, long-press silently does nothing — which the user
      // reasonably reads as "copying is broken." Buttons + radio
      // dialogs inside this container keep their normal tap
      // behaviour; SelectionContainer only intercepts the
      // long-press gesture on Text composables.
      SelectionContainer {
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AiActiveBanner()
            val unpairedMsg = tr(R.string.settings_unpaired)
            val labelNone = tr(R.string.settings_label_none)
            if (paired) {
                Text(tr(R.string.settings_paired_status), style = MaterialTheme.typography.titleMedium)
                Text(tr(R.string.settings_label_format, label.ifBlank { labelNone }))
                Text(tr(R.string.settings_push_url_format, url), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        settings.unpair()
                        paired = false
                        url = ""
                        label = ""
                        statusMessage = unpairedMsg
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(tr(R.string.settings_unpair_button))
                }
            } else {
                BilingualText(
                    R.string.settings_pair_intro,
                    style = MaterialTheme.typography.bodyMedium,
                )

                // QR scanner launcher. Returns the decoded text via
                // EXTRA_RESULT; on success we apply the setup data
                // the same way as the file-import path.
                val qrPairedMsg = tr(R.string.settings_pair_qr_ok)
                val qrFailedFmt = tr(R.string.settings_pair_qr_failed_format)
                val qrCancelledMsg = tr(R.string.settings_pair_qr_cancelled)
                val pairOkMsg = tr(R.string.settings_paired_ok)
                val pairFailedFmt = tr(R.string.settings_pair_failed_format)
                val qrLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    val text = result.data?.getStringExtra(QrScannerActivity.EXTRA_RESULT)
                    if (result.resultCode == android.app.Activity.RESULT_OK && !text.isNullOrEmpty()) {
                        when (val r = settings.applyPairingPayload(text)) {
                            is Settings.PairingResult.Ok -> {
                                paired = true
                                url = r.pushUrl
                                label = r.label ?: ""
                                statusMessage = qrPairedMsg
                            }
                            is Settings.PairingResult.Error -> {
                                statusMessage = qrFailedFmt.format(r.message)
                            }
                        }
                    } else if (result.resultCode != android.app.Activity.RESULT_CANCELED) {
                        statusMessage = qrCancelledMsg
                    }
                }
                val scanCtx = androidx.compose.ui.platform.LocalContext.current
                val fileLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    val fileTextResult = runCatching {
                        scanCtx.contentResolver.openInputStream(uri)?.use { stream ->
                            stream.bufferedReader(Charsets.UTF_8).readText()
                        } ?: throw IllegalStateException("file could not be opened")
                    }
                    fileTextResult.fold(
                        onSuccess = { fileText ->
                            when (val result = settings.applyPairingPayload(fileText)) {
                                is Settings.PairingResult.Ok -> {
                                    paired = true
                                    url = result.pushUrl
                                    label = result.label ?: ""
                                    statusMessage = pairOkMsg
                                }
                                is Settings.PairingResult.Error -> {
                                    statusMessage = pairFailedFmt.format(result.message)
                                }
                            }
                        },
                        onFailure = { error ->
                            statusMessage = pairFailedFmt.format(error.message ?: "file read failed")
                        },
                    )
                }

                // ----- Option 1: Scan QR -----
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            tr(R.string.settings_pair_option1_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            tr(R.string.settings_pair_option1_body),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(
                            onClick = {
                                qrLauncher.launch(
                                    android.content.Intent(scanCtx, QrScannerActivity::class.java)
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(tr(R.string.settings_pair_scan_button))
                        }
                    }
                }

                // ----- OR divider -----
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f))
                    Text(
                        tr(R.string.settings_or),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    HorizontalDivider(modifier = Modifier.weight(1f))
                }

                // ----- Option 2: Import pairing file -----
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            tr(R.string.settings_pair_option2_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            tr(R.string.settings_pair_option2_body),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(
                            onClick = {
                                fileLauncher.launch(
                                    arrayOf("application/json", "text/plain", "*/*")
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(tr(R.string.settings_pair_button))
                        }
                    }
                }
            }
            statusMessage?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium,
                     textAlign = TextAlign.Center,
                     modifier = Modifier.fillMaxWidth())
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            // Push transport section. The user picks ONE of two ways
            // their phone will receive alerts. Option A (in-app ntfy
            // receiver) is
            // entirely auto-wired and shown for awareness only — no
            // configuration here. Option B (UnifiedPush) is the
            // actionable path with a distributor picker + round-trip
            // self-test that runs before the registration is accepted.
            val pushCtx = androidx.compose.ui.platform.LocalContext.current
            var pushChannelChoice by remember {
                mutableStateOf(settings.pushChannelChoice)
            }
            fun selectPushChannel(choice: String) {
                pushChannelChoice = choice
                settings.pushChannelChoice = choice
                if (choice == Settings.PUSH_CHANNEL_NTFY) {
                    com.montathir.android.sources.NtfyHttpSubscriber.ensureRunning(pushCtx)
                } else {
                    com.montathir.android.sources.NtfyHttpSubscriber.stop(pushCtx)
                }
            }
            var upEndpoint by remember { mutableStateOf(settings.unifiedPushEndpoint) }
            var upVerified by remember { mutableStateOf(settings.unifiedPushVerified) }
            var upPendingId by remember { mutableStateOf(settings.pendingSelfTestEventId) }
            // Periodically re-poll Settings to surface async state
            // changes (registration completion, self-test pass/fail).
            // Cheap — happens only while this screen is composed.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                while (true) {
                    kotlinx.coroutines.delay(800)
                    upEndpoint = settings.unifiedPushEndpoint
                    upVerified = settings.unifiedPushVerified
                    upPendingId = settings.pendingSelfTestEventId
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr(R.string.settings_push_section_title), style = MaterialTheme.typography.titleSmall)
                BilingualText(
                    R.string.settings_push_section_intro,
                    style = MaterialTheme.typography.bodyMedium,
                )

                // ─── Option A — in-app ntfy receiver (auto-wired) ───
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp),
                           verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = pushChannelChoice == Settings.PUSH_CHANNEL_NTFY,
                                onCheckedChange = { checked ->
                                    if (checked) selectPushChannel(Settings.PUSH_CHANNEL_NTFY)
                                },
                            )
                            Text(
                                tr(R.string.settings_push_optionA_title),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        BilingualText(
                            R.string.settings_push_optionA_body,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                // ─── OR divider ───
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f))
                    Text(
                        tr(R.string.settings_or),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    HorizontalDivider(modifier = Modifier.weight(1f))
                }

                // ─── Option B — UnifiedPush ───
                // UnifiedPush — the FOSS-aligned federated path. The
                // user picks a distributor from a dropdown showing every
                // UnifiedPush-capable app installed on the phone; the
                // chosen distributor assigns an endpoint URL that the
                // operator's signal source POSTs to.
                var distributorMenuOpen by remember { mutableStateOf(false) }
                var availableDistributors by remember {
                    mutableStateOf(
                        org.unifiedpush.android.connector.UnifiedPush
                            .getDistributors(pushCtx)
                    )
                }
                val currentDistributor = remember(upEndpoint, distributorMenuOpen) {
                    runCatching {
                        org.unifiedpush.android.connector.UnifiedPush
                            .getSavedDistributor(pushCtx)
                    }.getOrNull()
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp),
                           verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = pushChannelChoice == Settings.PUSH_CHANNEL_UNIFIED_PUSH,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        selectPushChannel(Settings.PUSH_CHANNEL_UNIFIED_PUSH)
                                    }
                                },
                            )
                            Text(
                                tr(R.string.settings_push_optionB_title),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        BilingualText(
                            R.string.settings_push_optionB_body,
                            style = MaterialTheme.typography.bodySmall,
                        )

                        if (upEndpoint != null) {
                            // Already registered. Show verification
                            // banner first (before the URL) — the URL
                            // shouldn't be "accepted" until verified.
                            val banner = when {
                                upVerified -> Triple(
                                    tr(R.string.settings_push_verified_title),
                                    tr(R.string.settings_push_verified_body),
                                    androidx.compose.ui.graphics.Color(0xFF1B5E20),
                                )
                                upPendingId != null -> Triple(
                                    tr(R.string.settings_push_verifying_title),
                                    tr(R.string.settings_push_verifying_body),
                                    androidx.compose.ui.graphics.Color(0xFF8D6E00),
                                )
                                else -> Triple(
                                    tr(R.string.settings_push_unverified_title),
                                    tr(R.string.settings_push_unverified_body),
                                    androidx.compose.ui.graphics.Color(0xFFB71C1C),
                                )
                            }
                            Surface(
                                color = banner.third,
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text(
                                        banner.first,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = androidx.compose.ui.graphics.Color.White,
                                    )
                                    Text(
                                        banner.second,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = androidx.compose.ui.graphics.Color.White,
                                    )
                                }
                            }
                            currentDistributor?.let {
                                Text(
                                    tr(R.string.settings_push_distributor_format, distributorLabel(pushCtx, it)),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                            Text(
                                tr(R.string.settings_push_endpoint_label),
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(
                                upEndpoint!!,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                            )
                            val clipboardLabel = tr(R.string.settings_push_clipboard_label)
                            val urlCopiedMsg = tr(R.string.settings_push_url_copied)
                            val retestMsg = tr(R.string.settings_push_retest_fired)
                            val unregMsg = tr(R.string.settings_push_unregistered)
                            Row(modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = pushCtx.getSystemService(
                                            android.content.Context.CLIPBOARD_SERVICE
                                        ) as android.content.ClipboardManager
                                        cm.setPrimaryClip(
                                            android.content.ClipData.newPlainText(
                                                clipboardLabel,
                                                upEndpoint,
                                            )
                                        )
                                        statusMessage = urlCopiedMsg
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        tr(R.string.settings_push_copy_url),
                                        maxLines = 2,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        com.montathir.android.UnifiedPushSelfTest.start(pushCtx)
                                        upPendingId = settings.pendingSelfTestEventId
                                        upVerified = false
                                        statusMessage = retestMsg
                                    },
                                    enabled = pushChannelChoice == Settings.PUSH_CHANNEL_UNIFIED_PUSH,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        tr(R.string.settings_push_retest),
                                        maxLines = 2,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        availableDistributors = org.unifiedpush.android
                                            .connector.UnifiedPush.getDistributors(pushCtx)
                                        distributorMenuOpen = true
                                    },
                                    enabled = pushChannelChoice == Settings.PUSH_CHANNEL_UNIFIED_PUSH,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        tr(R.string.settings_push_change),
                                        maxLines = 2,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        org.unifiedpush.android.connector.UnifiedPush
                                            .unregisterApp(pushCtx)
                                        upEndpoint = null
                                        upVerified = false
                                        upPendingId = null
                                        settings.unifiedPushEndpoint = null
                                        settings.unifiedPushVerified = false
                                        settings.pendingSelfTestEventId = null
                                        statusMessage = unregMsg
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        tr(R.string.settings_push_unregister),
                                        maxLines = 2,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        } else {
                            // Not registered. Show a "Pick distributor"
                            // button that drops a menu of installed
                            // distributors. If none is installed, show
                            // a hint instead.
                            val noDistMsg = tr(R.string.settings_push_no_distributor)
                            val regReqFmt = tr(R.string.settings_push_registration_requested_format)
                            Box {
                                Button(
                                    onClick = {
                                        availableDistributors = org.unifiedpush.android
                                            .connector.UnifiedPush.getDistributors(pushCtx)
                                        if (availableDistributors.isEmpty()) {
                                            statusMessage = noDistMsg
                                        } else {
                                            distributorMenuOpen = true
                                        }
                                    },
                                    enabled = pushChannelChoice == Settings.PUSH_CHANNEL_UNIFIED_PUSH,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(tr(R.string.settings_push_pick_distributor))
                                }
                                DropdownMenu(
                                    expanded = distributorMenuOpen,
                                    onDismissRequest = { distributorMenuOpen = false },
                                ) {
                                    availableDistributors.forEach { pkg ->
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(distributorLabel(pushCtx, pkg))
                                                    Text(
                                                        pkg,
                                                        style = MaterialTheme.typography.labelSmall,
                                                    )
                                                }
                                            },
                                            onClick = {
                                                distributorMenuOpen = false
                                                org.unifiedpush.android.connector.UnifiedPush
                                                    .saveDistributor(pushCtx, pkg)
                                                org.unifiedpush.android.connector.UnifiedPush
                                                    .registerApp(pushCtx)
                                                statusMessage = regReqFmt.format(distributorLabel(pushCtx, pkg))
                                                upEndpoint = settings.unifiedPushEndpoint
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        // Same dropdown reused for the "Change" path —
                        // appears when distributorMenuOpen is true while
                        // already registered. Compose draws the menu
                        // anchored to whatever Box is currently expanded;
                        // the simplest setup is a second instance here
                        // so the "Change" button has its own anchor.
                        val switchingFmt = tr(R.string.settings_push_switching_format)
                        if (upEndpoint != null) {
                            Box {
                                DropdownMenu(
                                    expanded = distributorMenuOpen,
                                    onDismissRequest = { distributorMenuOpen = false },
                                ) {
                                    availableDistributors.forEach { pkg ->
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(distributorLabel(pushCtx, pkg))
                                                    Text(
                                                        pkg,
                                                        style = MaterialTheme.typography.labelSmall,
                                                    )
                                                }
                                            },
                                            onClick = {
                                                distributorMenuOpen = false
                                                // Switching distributor: unregister from
                                                // the old one first so we don't leak the
                                                // existing endpoint, then register fresh.
                                                org.unifiedpush.android.connector.UnifiedPush
                                                    .unregisterApp(pushCtx)
                                                org.unifiedpush.android.connector.UnifiedPush
                                                    .saveDistributor(pushCtx, pkg)
                                                org.unifiedpush.android.connector.UnifiedPush
                                                    .registerApp(pushCtx)
                                                statusMessage = switchingFmt.format(distributorLabel(pushCtx, pkg))
                                                upEndpoint = settings.unifiedPushEndpoint
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            InternalChannelsSection(
                settings = settings,
                onStatus = { statusMessage = it },
            )

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            // Lock-screen privacy toggle. When ON (default), alarm
            // subject/summary are hidden on the lock screen behind a
            // "Locked - unlock to view" placeholder until the user
            // authenticates with PIN/biometric. The notification
            // posted to the system shade also picks up
            // VISIBILITY_PRIVATE so its lock-screen preview hides the
            // body. Action buttons (Snooze / Ack / custom) are ALWAYS
            // gated by unlock regardless of this toggle.
            var hideOnLock by remember { mutableStateOf(settings.hideOnLockScreen) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr(R.string.settings_hideonlock_title),
                             style = MaterialTheme.typography.titleSmall)
                        BilingualText(
                            R.string.settings_hideonlock_body,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val hideOnMsg = tr(R.string.settings_hideonlock_on_status)
                    val hideOffMsg = tr(R.string.settings_hideonlock_off_status)
                    Switch(
                        checked = hideOnLock,
                        onCheckedChange = { value ->
                            hideOnLock = value
                            settings.hideOnLockScreen = value
                            statusMessage = if (value) hideOnMsg else hideOffMsg
                        },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            // OLED dark-mode toggle. Pure-black surfaces in dark
            // mode for AMOLED panels — saves battery and makes
            // "dark" actually look dark instead of Material's
            // near-black gray. Has effect only when the system is
            // in dark mode; light-mode users see no change. Flipping
            // this triggers an Activity recreation so the new color
            // scheme picks up.
            val ctxTheme = androidx.compose.ui.platform.LocalContext.current
            var themeMode by remember { mutableStateOf(settings.themeMode) }
            val themeUpdatedFormat = tr(R.string.settings_theme_updated_format)
            val themeOptions = listOf(
                Settings.THEME_LIGHT to tr(R.string.settings_theme_light),
                Settings.THEME_DARK to tr(R.string.settings_theme_dark),
                Settings.THEME_OLED to tr(R.string.settings_theme_oled),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    tr(R.string.settings_theme_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                BilingualText(
                    R.string.settings_theme_body,
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    themeOptions.forEach { (mode, label) ->
                        val selected = themeMode == mode
                        if (selected) {
                            Button(
                                onClick = {},
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(label, maxLines = 2, textAlign = TextAlign.Center)
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    themeMode = mode
                                    settings.themeMode = mode
                                    statusMessage = themeUpdatedFormat.format(label)
                                    (ctxTheme as? android.app.Activity)?.recreate()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(label, maxLines = 2, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            // Full-screen takeover even when the phone's screen is on.
            // Off by default — Android's default is a heads-up
            // notification on an unlocked screen, which is less
            // intrusive. On for users / operators (medical, on-call)
            // who depend on the alarm reaching them within seconds
            // regardless of screen state.
            var fsOn by remember { mutableStateOf(settings.fullScreenWhenScreenOn) }
            val fsOnStatusOn = tr(R.string.settings_fullscreen_on_status)
            val fsOnStatusOff = tr(R.string.settings_fullscreen_off_status)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            tr(R.string.settings_fullscreen_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        BilingualText(
                            R.string.settings_fullscreen_body,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = fsOn,
                        onCheckedChange = { value ->
                            fsOn = value
                            settings.fullScreenWhenScreenOn = value
                            statusMessage = if (value) fsOnStatusOn else fsOnStatusOff
                        },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            // Alarm sound picker. Launches the system ringtone picker
            // scoped to TYPE_ALARM so the user only sees alarm-class
            // tones (not generic notification or ringtone sounds). The
            // chosen URI is stored in Settings and read by AlarmNotifier
            // when (re-)creating the alarm notification channel.
            val ctxForRingtone = androidx.compose.ui.platform.LocalContext.current
            var alarmSoundLabel by remember {
                mutableStateOf(currentAlarmSoundLabel(ctxForRingtone, settings))
            }
            val alarmSoundUpdatedMsg = tr(R.string.settings_alarm_sound_updated)
            val alarmSoundRevertedMsg = tr(R.string.settings_alarm_sound_reverted)
            val pickerTitle = tr(R.string.settings_alarm_sound_picker_title)
            val ringtonePickerLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (result.resultCode == android.app.Activity.RESULT_OK) {
                    val picked: android.net.Uri? = result.data?.let { data ->
                        // Typed overload available at minSdk = 33; no
                        // deprecation suppression needed.
                        data.getParcelableExtra(
                            android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI,
                            android.net.Uri::class.java,
                        )
                    }
                    settings.alarmSoundUri = picked?.toString()
                    alarmSoundLabel = currentAlarmSoundLabel(ctxForRingtone, settings)
                    statusMessage = alarmSoundUpdatedMsg
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tr(R.string.settings_alarm_sound_title), style = MaterialTheme.typography.titleSmall)
                BilingualText(
                    R.string.settings_alarm_sound_body,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    tr(R.string.settings_alarm_sound_current_format, alarmSoundLabel),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val intent = android.content.Intent(
                                android.media.RingtoneManager.ACTION_RINGTONE_PICKER
                            ).apply {
                                putExtra(
                                    android.media.RingtoneManager.EXTRA_RINGTONE_TYPE,
                                    android.media.RingtoneManager.TYPE_ALARM,
                                )
                                putExtra(
                                    android.media.RingtoneManager.EXTRA_RINGTONE_TITLE,
                                    pickerTitle,
                                )
                                putExtra(
                                    android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT,
                                    true,
                                )
                                putExtra(
                                    android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT,
                                    false,
                                )
                                // Pre-select the current pick (or system default) so the
                                // picker opens with the right tone highlighted.
                                val current = settings.alarmSoundUri?.let {
                                    runCatching { android.net.Uri.parse(it) }.getOrNull()
                                } ?: android.media.RingtoneManager.getDefaultUri(
                                    android.media.RingtoneManager.TYPE_ALARM
                                )
                                putExtra(
                                    android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,
                                    current,
                                )
                            }
                            ringtonePickerLauncher.launch(intent)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(tr(R.string.settings_alarm_sound_change))
                    }
                    if (settings.alarmSoundUri != null) {
                        OutlinedButton(
                            onClick = {
                                settings.alarmSoundUri = null
                                alarmSoundLabel = currentAlarmSoundLabel(ctxForRingtone, settings)
                                statusMessage = alarmSoundRevertedMsg
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                tr(R.string.settings_alarm_sound_reset),
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            // Language picker — applies via the system LocaleManager
            // directly. minSdk 33 makes this the only path; older
            // back-port shims were removed when the floor was raised.
            // The setting is app-scoped: it never changes the system
            // language.
            LanguageSection(
                onChanged = { newLabel ->
                    statusMessage = newLabel
                },
            )

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()

            // No user-facing region picker. The category-badge
            // graying logic uses `Locale.getDefault().country`
            // directly — the OS-reported region. Removed because a
            // manual override would let a user spoof themselves into
            // a more-permissive jurisdiction (e.g. set "Global — never
            // gray" while physically in DZ) and the receiver would
            // happily comply. The legal architecture of honest
            // disclosure depends on the region being whatever the
            // device legitimately reports, not an in-app toggle. If
            // the user wants the region to change, they go through
            // Android Settings → System → Languages, which is the
            // OS-level path that requires no spoofing UI from us.

            // License entry — view current declaration / change it
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val current = settings.declaredLicense
            val licenseNoneStr = tr(R.string.settings_license_none)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tr(R.string.settings_license_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    tr(R.string.settings_license_current_format, current ?: licenseNoneStr),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (settings.licenseDeclaredAt != null) {
                    Text(
                        tr(R.string.settings_license_declared_at_format, settings.licenseDeclaredAt!!),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(
                    onClick = {
                        ctx.startActivity(
                            android.content.Intent(ctx, WelcomeActivity::class.java)
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(tr(R.string.settings_license_change))
                }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            BilingualText(
                R.string.settings_footer,
                style = MaterialTheme.typography.bodySmall,
            )
        }
      }  // end SelectionContainer
    }
}

private data class InternalChannelUi(
    val id: String,
    val title: String,
    val body: String,
    val group: String,
)

@Composable
private fun InternalChannelsSection(
    settings: Settings,
    onStatus: (String) -> Unit,
) {
    val ctx = LocalContext.current
    var enabledChannels by remember {
        mutableStateOf(settings.enabledInternalChannels)
    }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val criticalGroup = tr(R.string.settings_internal_channels_group_critical)
    val updatesGroup = tr(R.string.settings_internal_channels_group_updates)
    val fallbackGroup = tr(R.string.settings_internal_channels_group_fallback)
    val options = listOf(
        InternalChannelUi(
            id = Settings.INTERNAL_CHANNEL_OUTAGE,
            title = trSingle(R.string.internal_channel_outage_label),
            body = tr(R.string.internal_channel_outage_desc),
            group = criticalGroup,
        ),
        InternalChannelUi(
            id = Settings.INTERNAL_CHANNEL_SECURITY,
            title = trSingle(R.string.internal_channel_security_label),
            body = tr(R.string.internal_channel_security_desc),
            group = criticalGroup,
        ),
        InternalChannelUi(
            id = Settings.INTERNAL_CHANNEL_MILESTONE,
            title = trSingle(R.string.internal_channel_milestone_label),
            body = tr(R.string.channel_milestone_desc),
            group = updatesGroup,
        ),
        InternalChannelUi(
            id = Settings.INTERNAL_CHANNEL_INFO,
            title = trSingle(R.string.internal_channel_info_label),
            body = tr(R.string.internal_channel_info_desc),
            group = updatesGroup,
        ),
        InternalChannelUi(
            id = Settings.INTERNAL_CHANNEL_OTHER,
            title = trSingle(R.string.internal_channel_other_label),
            body = tr(R.string.internal_channel_other_desc),
            group = fallbackGroup,
        ),
    )

    val statusFormat = tr(R.string.settings_internal_channel_status_format)
    val onText = tr(R.string.settings_internal_channel_on)
    val offText = tr(R.string.settings_internal_channel_off)
    val notificationCategoriesUnavailable =
        tr(R.string.settings_notification_categories_unavailable)
    fun setChannel(option: InternalChannelUi, enabled: Boolean) {
        settings.setInternalChannelEnabled(option.id, enabled)
        enabledChannels = settings.enabledInternalChannels
        onStatus(statusFormat.format(option.title, if (enabled) onText else offText))
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    tr(R.string.settings_internal_channels_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                BilingualText(
                    R.string.settings_internal_channels_body,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    tr(
                        R.string.settings_internal_channels_enabled_count_format,
                        enabledChannels.size,
                        options.size,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            RequiredAlarmTile()

            InternalChannelGroup(
                title = criticalGroup,
                options = options.filter { it.group == criticalGroup },
                enabledChannels = enabledChannels,
                onToggle = ::setChannel,
            )
            InternalChannelGroup(
                title = updatesGroup,
                options = options.filter { it.group == updatesGroup },
                enabledChannels = enabledChannels,
                onToggle = ::setChannel,
            )
            InternalChannelGroup(
                title = fallbackGroup,
                options = options.filter { it.group == fallbackGroup },
                enabledChannels = enabledChannels,
                onToggle = ::setChannel,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        searchQuery = ""
                        searchOpen = true
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        trSingle(R.string.settings_internal_channels_search),
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
                OutlinedButton(
                    onClick = {
                        val categoriesIntent = android.content.Intent(
                            android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                        ).putExtra(
                            android.provider.Settings.EXTRA_APP_PACKAGE,
                            ctx.packageName,
                        )
                        runCatching {
                            ctx.startActivity(categoriesIntent)
                        }.onFailure {
                            val fallbackIntent = android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            ).setData(android.net.Uri.parse("package:${ctx.packageName}"))
                            runCatching {
                                ctx.startActivity(fallbackIntent)
                            }.onFailure {
                                onStatus(notificationCategoriesUnavailable)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        trSingle(R.string.settings_notification_categories_open),
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    if (searchOpen) {
        val normalizedQuery = searchQuery.trim()
        val filtered = if (normalizedQuery.isEmpty()) {
            options
        } else {
            options.filter { option ->
                option.title.contains(normalizedQuery, ignoreCase = true) ||
                    option.body.contains(normalizedQuery, ignoreCase = true) ||
                    option.group.contains(normalizedQuery, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { searchOpen = false },
            title = { Text(tr(R.string.settings_internal_channels_dialog_title)) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text(trSingle(R.string.settings_internal_channels_search_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RequiredAlarmTile()
                    if (filtered.isEmpty()) {
                        Text(
                            tr(R.string.settings_internal_channels_no_results),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        listOf(criticalGroup, updatesGroup, fallbackGroup).forEach { group ->
                            val groupOptions = filtered.filter { it.group == group }
                            if (groupOptions.isNotEmpty()) {
                                InternalChannelGroup(
                                    title = group,
                                    options = groupOptions,
                                    enabledChannels = enabledChannels,
                                    onToggle = ::setChannel,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { searchOpen = false }) {
                    Text(tr(R.string.welcome_close))
                }
            },
        )
    }
}

@Composable
private fun RequiredAlarmTile() {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                tr(R.string.settings_internal_channels_alarm_required_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                tr(R.string.settings_internal_channels_alarm_required_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun InternalChannelGroup(
    title: String,
    options: List<InternalChannelUi>,
    enabledChannels: Set<String>,
    onToggle: (InternalChannelUi, Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        options.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { option ->
                    InternalChannelTile(
                        option = option,
                        enabled = option.id in enabledChannels,
                        onToggle = { onToggle(option, it) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun InternalChannelTile(
    option: InternalChannelUi,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    ElevatedCard(
        modifier = modifier
            .heightIn(min = 112.dp)
            .clickable { onToggle(!enabled) },
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (enabled) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    option.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Checkbox(
                    checked = enabled,
                    onCheckedChange = onToggle,
                )
            }
            Text(
                option.body,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Language-picker section. Single source of truth is
 *  `LocaleManager.applicationLocales`; an empty list means "follow
 *  the system default." Selecting a language assigns a new
 *  `LocaleList` to `LocaleManager`, which persists the selection
 *  across reboots and surfaces the per-app entry under system
 *  Settings → Apps → Montathir → Language. The trailing
 *  `recreate()` makes the change visible to the Compose tree on
 *  the next render — see CLAUDE.md `Language switching primitive`. */
@Composable
private fun LanguageSection(onChanged: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val settings = remember(ctx) { Settings(ctx) }

    var pickerOpen by remember { mutableStateOf(false) }
    // Pending AI-locale tap awaiting consent. When non-null, the
    // consent dialog is shown; cancelling clears this without
    // applying the locale change. Only AI-translated picks route
    // through this two-step path; human-vetted picks apply directly
    // from the picker.
    var pendingAiTag by remember { mutableStateOf<String?>(null) }
    var bilingualMode by remember { mutableStateOf(settings.bilingualMode) }

    val systemDefault = tr(R.string.settings_language_system)
    val englishLabel = tr(R.string.settings_language_english)
    val frenchLabel = tr(R.string.settings_language_french)
    val arabicLabel = tr(R.string.settings_language_arabic)
    val pashtoLabel = tr(R.string.settings_language_pashto)
    val kabyleLabel = tr(R.string.settings_language_kabyle)
    val chineseLabel = tr(R.string.settings_language_chinese)
    val japaneseLabel = tr(R.string.settings_language_japanese)
    val maldivianLabel = tr(R.string.settings_language_maldivian)
    fun labelFor(tag: String?): String = when (tag) {
        null, "" -> systemDefault
        "en" -> englishLabel
        "fr" -> frenchLabel
        "ar" -> arabicLabel
        "ps" -> pashtoLabel
        "kab" -> kabyleLabel
        "zh" -> chineseLabel
        "ja" -> japaneseLabel
        "dv" -> maldivianLabel
        else -> tag
    }

    // Read the active locale tag from the in-Compose state holder
    // — `LocaleState.activeTag` is the source of truth across the
    // app and is kept in sync with the system LocaleManager.
    val current = LocaleState.activeTag

    fun applyLocale(tag: String?) {
        // `LocaleState.apply(...)` (a) writes to LocaleManager so
        // the choice persists across reboots and surfaces in
        // system Settings → Apps → Montathir → Language, and (b)
        // updates the in-Compose state which `LocalizedApp`
        // observes — that triggers the immediate localized-context swap.
        // No `recreate()`: the activity declares
        // `configChanges="locale|layoutDirection"` in the manifest
        // so the system does not recreate it either.
        LocaleState.apply(ctx, tag)
        onChanged(labelFor(tag))
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            tr(R.string.settings_language_title),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            tr(R.string.settings_language_body),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            tr(R.string.settings_language_current_format, labelFor(current.value)),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            onClick = { pickerOpen = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(tr(R.string.settings_language_change))
        }

        // Bilingual toggle is shown ONLY when the active locale is
        // AI-translated. For human-vetted locales the toggle has no
        // effect, so hiding it avoids confusion. The toggle here is
        // the same backing store the consent dialog mutates.
        val activeInfo = activeLocaleInfo()
        if (activeInfo?.isAiTranslated == true && activeInfo.verificationLocale != null) {
            val verifLabel = labelFor(activeInfo.verificationLocale)
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        tr(R.string.settings_bilingual_toggle_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        tr(R.string.settings_bilingual_toggle_body_format,
                           activeInfo.displayName, verifLabel),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = bilingualMode,
                    onCheckedChange = { value ->
                        bilingualMode = value
                        settings.bilingualMode = value
                        // Force a recomposition by re-applying the
                        // current locale: tr() reads bilingualMode at
                        // composition time, so we need every active
                        // composable to recompose.
                        applyLocale(current.value)
                    },
                )
            }
        }
    }

    // ----- Picker dialog -----
    if (pickerOpen) {
        val options = listOf(
            Triple(null, systemDefault, false),
            Triple("en", englishLabel, false),
            Triple("fr", frenchLabel, false),
            Triple("ar", arabicLabel, false),
            // AI-translated locales stay underneath the verified set.
            Triple("ps", pashtoLabel, true),
            Triple("kab", kabyleLabel, true),
            Triple("zh", chineseLabel, true),
            Triple("ja", japaneseLabel, true),
            Triple("dv", maldivianLabel, true),
        )
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text(tr(R.string.settings_language_dialog_title)) },
            text = {
                // Each option lives in its own elevated "bubble" Card
                // so options read as discrete tappable choices rather
                // than a list of radios. Spacing between cards is
                // larger than the inner card padding so the visual
                // grouping reads top-down at a glance.
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    options.forEach { (tag, label, isAi) ->
                        val selected = current.value == tag
                        LanguagePickerOption(
                            tag = tag,
                            label = label,
                            isAi = isAi,
                            selected = selected,
                            onClick = {
                                pickerOpen = false
                                if (isAi && tag != null) {
                                    // Route to consent dialog BEFORE
                                    // applying the locale. Pre-check
                                    // bilingual mode to its current
                                    // persisted value (defaults true
                                    // on first run).
                                    bilingualMode = settings.bilingualMode
                                    pendingAiTag = tag
                                } else {
                                    applyLocale(tag)
                                }
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickerOpen = false }) {
                    Text(tr(R.string.welcome_close))
                }
            },
        )
    }

    // ----- AI-consent dialog (the FIRST thing the user sees on AI pick) -----
    //
    // The disclaimer must reach the user in a language they actually
    // read, no matter what language the app is currently in. So every
    // piece of text in this dialog is rendered in the AI locale's
    // verification language (Arabic for ps) on top of the AI locale
    // itself (Pashto), interleaved paragraph-by-paragraph via
    // bilingualString(). Falls back to plain `tr()` when the
    // verification locale is missing for any reason.
    val pending = pendingAiTag
    if (pending != null) {
        val info = com.montathir.android.model.Locales.byTag(pending)
        val aiName = info?.displayName ?: pending
        val verifTag = info?.verificationLocale
        val verifLabel = labelFor(verifTag)

        // Bilingual text helper bound to this consent's pair: vetted
        // (Arabic) on top, AI (Pashto) below. Inline closure so we
        // don't repeat the ctx + tag arguments at every call site.
        fun consentText(@androidx.annotation.StringRes id: Int, vararg args: Any): String {
            return if (verifTag != null) {
                bilingualString(ctx, id, verifTag, pending, *args)
            } else {
                ctx.getString(id, *args)
            }
        }

        AlertDialog(
            onDismissRequest = { pendingAiTag = null },
            title = {
                if (verifTag != null) {
                    BilingualTextFixed(
                        id = R.string.ai_consent_title,
                        vettedTag = verifTag,
                        aiTag = pending,
                        style = MaterialTheme.typography.titleMedium,
                    )
                } else {
                    Text(consentText(R.string.ai_consent_title))
                }
            },
            text = {
                // Material3 AlertDialog doesn't auto-scroll its `text`
                // slot. The bilingual body (Arabic + Pashto interleaved)
                // is roughly 2× the length of a single-language version
                // and overflows on most phones. Wrap in a vertical
                // scroller AND cap the height so the confirm/dismiss
                // buttons remain visible no matter how long the body
                // grows.
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (verifTag != null) {
                        BilingualTextFixed(
                            id = R.string.ai_consent_body_format,
                            vettedTag = verifTag,
                            aiTag = pending,
                            formatArgs = arrayOf(aiName),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (info != null && com.montathir.android.model.Locales.shouldSurfaceAiDifficulty(ctx, info)) {
                            BilingualTextFixed(
                                id = R.string.ai_consent_difficulty_format,
                                vettedTag = verifTag,
                                aiTag = pending,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } else {
                        Text(
                            consentText(R.string.ai_consent_body_format, aiName),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (verifTag != null) {
                                BilingualTextFixed(
                                    id = R.string.ai_consent_bilingual_label_format,
                                    vettedTag = verifTag,
                                    aiTag = pending,
                                    formatArgs = arrayOf(aiName, verifLabel),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                BilingualTextFixed(
                                    id = R.string.ai_consent_bilingual_help_format,
                                    vettedTag = verifTag,
                                    aiTag = pending,
                                    formatArgs = arrayOf(aiName, verifLabel),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            } else {
                                Text(consentText(R.string.ai_consent_bilingual_label_format,
                                                 aiName, verifLabel),
                                     style = MaterialTheme.typography.titleSmall)
                                Text(consentText(R.string.ai_consent_bilingual_help_format,
                                                 aiName, verifLabel),
                                     style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Switch(
                            checked = bilingualMode,
                            onCheckedChange = { bilingualMode = it },
                        )
                    }
                }
            },
            // Both action buttons live inside `confirmButton` as a
            // single Row with equal weights so they render
            // 50/50 instead of one full-width / one wrapped — Material3
            // AlertDialog's default `Cancel | Confirm` pair sizes each
            // button to its content width, which produces a lopsided
            // layout when one label is much longer than the other (and
            // the bilingual labels here can be very different lengths).
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { pendingAiTag = null },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            consentText(R.string.ai_consent_cancel),
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Button(
                        onClick = {
                            settings.bilingualMode = bilingualMode
                            val tag = pending
                            pendingAiTag = null
                            applyLocale(tag)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            consentText(R.string.ai_consent_use_anyway),
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            },
        )
    }
}

/**
 * One option row in the language picker. Extracted as a top-level
 * composable so Compose UI tests can render it in isolation without
 * standing up the whole Settings screen.
 *
 * Shape: an `ElevatedCard` "bubble". Selected state uses the theme's
 * `secondaryContainer` fill; unselected uses `surface`. Clicking the
 * card invokes `onClick` — the caller decides whether to apply the
 * locale directly or route through the AI-consent dialog.
 *
 * Body: for AI-translated locales (`isAi == true` and the tag resolves
 * in `Locales.ALL`), renders a 4-tier provenance stack:
 *   1. local-language display name (Pashto script) — `bodyLarge`
 *   2. verification-locale display name (Arabic) — `bodyMedium`,
 *      `onSurface @ 0.7α`
 *   3. AI marker in the local language — `labelSmall`,
 *      `error @ 0.85α`
 *   4. AI marker in the verification language — `labelSmall`,
 *      `error @ 0.6α`
 * For non-AI locales, renders the single supplied `label`.
 */
@Composable
internal fun LanguagePickerOption(
    tag: String?,
    label: String,
    isAi: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val ctx = LocalContext.current
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (selected)
                MaterialTheme.colorScheme.secondaryContainer
            else
                MaterialTheme.colorScheme.surface,
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(8.dp))
            Column {
                val info = tag?.let { com.montathir.android.model.Locales.byTag(it) }
                if (isAi && info != null) {
                    val verifTag = info.verificationLocale
                    Text(
                        info.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    info.vettedDisplayName?.let { vetted ->
                        Text(
                            vetted,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.7f),
                            ),
                        )
                    }
                    val markerLocal = stringInLocale(
                        ctx, R.string.settings_language_ai_marker, info.tag
                    ).trimStart(' ', '·').trim()
                    Text(
                        markerLocal,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MaterialTheme.colorScheme.error
                                .copy(alpha = 0.85f),
                        ),
                    )
                    if (verifTag != null) {
                        val markerVetted = stringInLocale(
                            ctx, R.string.settings_language_ai_marker, verifTag
                        ).trimStart(' ', '·').trim()
                        Text(
                            markerVetted,
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MaterialTheme.colorScheme.error
                                    .copy(alpha = 0.6f),
                            ),
                        )
                    }
                } else {
                    Text(label)
                }
            }
        }
    }
}

/** Persistent inline banner shown at the top of Settings when the
 *  active locale is AI-translated. Always visible, not dismissible —
 *  the AI-provenance state must stay one glance away as long as the
 *  user is in this locale. Clicking the banner is a no-op; the user
 *  changes language via the Language section below. */
@Composable
private fun AiActiveBanner() {
    val info = activeLocaleInfo() ?: return
    if (!info.isAiTranslated) return
    val ctx = LocalContext.current
    val settings = remember(ctx) { Settings(ctx) }
    var bilingualOn by remember { mutableStateOf(settings.bilingualMode) }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    "⚠  ",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                BilingualText(
                    R.string.ai_active_banner_format, info.displayName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    secondaryStyle = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.75f),
                    ),
                )
            }
            // One-tap toggle for the bilingual stack — saves the
            // user a trip to Settings → Language. Per CLAUDE.md
            // `Per-string provenance` and the bilingual-toggle
            // contract: turning this on shows the verification-
            // locale text alongside every AI string (except those
            // a fluent reviewer has signed off on via vettedKeys);
            // turning it off shows only the AI string.
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = {
                    bilingualOn = !bilingualOn
                    settings.bilingualMode = bilingualOn
                    // Force a recompose by re-applying the active
                    // locale state — `tr()` / BilingualText read
                    // `settings.bilingualMode` at composition time
                    // and need a state-flip nudge to re-evaluate.
                    LocaleState.activeTag.value = LocaleState.activeTag.value
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (bilingualOn)
                        tr(R.string.ai_banner_bilingual_off_button)
                    else
                        tr(R.string.ai_banner_bilingual_on_button),
                )
            }
        }
    }
}

/** Resolve a UnifiedPush distributor package id to a human-readable
 *  app label via PackageManager. Falls back to the package id itself
 *  when the app is missing or the label can't be loaded. Pure function
 *  — no side effects, safe to call from any Compose recomposition. */
private fun distributorLabel(ctx: android.content.Context, pkg: String): String {
    return runCatching {
        val pm = ctx.packageManager
        val info = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(info).toString()
    }.getOrElse { pkg }
}

/** Resolve the current alarm-tone URI to a human-readable title via
 *  RingtoneManager. Falls back to "System default" when no custom
 *  pick is stored, "Unknown alarm tone" when the stored URI fails to
 *  resolve (e.g. tone deleted from the device). */
private fun currentAlarmSoundLabel(ctx: android.content.Context, settings: Settings): String {
    val uriStr = settings.alarmSoundUri
    if (uriStr.isNullOrBlank()) return ctx.getString(R.string.settings_alarm_sound_default)
    val uri = runCatching { android.net.Uri.parse(uriStr) }.getOrNull()
        ?: return ctx.getString(R.string.settings_alarm_sound_unknown)
    val ringtone = android.media.RingtoneManager.getRingtone(ctx, uri)
    val title = ringtone?.getTitle(ctx)
    return title?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.settings_alarm_sound_custom)
}
