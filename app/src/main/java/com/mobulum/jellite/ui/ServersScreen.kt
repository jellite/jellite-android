package com.mobulum.jellite.ui

import android.app.Activity
import android.security.KeyChain
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.StarRate
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.mobulum.jellite.AppContainer
import com.mobulum.jellite.BuildConfig
import com.mobulum.jellite.R
import com.mobulum.jellite.data.PlayerSettings
import com.mobulum.jellite.data.api.JellyfinApiClient
import com.mobulum.jellite.data.api.MtlsErrorReason
import com.mobulum.jellite.data.api.MtlsRequiredException
import com.mobulum.jellite.data.db.ServerProfileEntity
import com.mobulum.jellite.review.InAppReviewManager
import com.mobulum.jellite.security.MtlsConfig
import com.mobulum.jellite.security.MtlsHandshakeProbe
import com.mobulum.jellite.security.MtlsMode
import com.mobulum.jellite.security.MtlsSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServersScreen(
    container: AppContainer,
    onSyncAndOpenLibrary: (ServerProfileEntity) -> Unit,
    onServerConnected: (ServerProfileEntity) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val servers by container.servers.collectAsStateWithLifecycle()
    val settings by container.playerSettings.collectAsStateWithLifecycle()

    var serverUrl by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var mtlsModeName by rememberSaveable { mutableStateOf(MtlsMode.NONE.name) }
    val mtlsMode = remember(mtlsModeName) {
        MtlsMode.entries.firstOrNull { it.name == mtlsModeName } ?: MtlsMode.NONE
    }
    var certBytes by remember { mutableStateOf<ByteArray?>(null) }
    var certPassphrase by remember { mutableStateOf("") }
    var certPassphraseVisible by rememberSaveable { mutableStateOf(false) }
    var keyChainAlias by rememberSaveable { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by rememberSaveable { mutableStateOf(false) }
    var mtlsHintRequired by rememberSaveable { mutableStateOf(false) }
    var addServerExpanded by rememberSaveable { mutableStateOf(false) }
    var isWorking by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(0L) }

    val latestCertBytes by rememberUpdatedState(certBytes)
    DisposableEffect(Unit) {
        onDispose {
            password = ""
            certPassphrase = ""
            latestCertBytes?.fill(0)
            certBytes = null
        }
    }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { container.audioCacheManager.cachedBytes() }
    }

    LaunchedEffect(servers.isEmpty()) {
        if (servers.isEmpty()) {
            addServerExpanded = true
        }
    }

    val p12Picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }
                    certBytes?.fill(0)
                    certBytes = bytes
                    statusMessage = context.getString(R.string.mtls_cert_loaded)
                    statusIsError = false
                    mtlsHintRequired = false
                } catch (e: Exception) {
                    statusMessage = e.message ?: context.getString(R.string.error_connection_generic)
                    statusIsError = true
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header", contentType = "header") {
            Text(stringResource(R.string.tab_servers), style = MaterialTheme.typography.headlineSmall)
        }

        items(
            items = servers,
            key = { it.id },
            contentType = { "server" },
        ) { server ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(server.name, style = MaterialTheme.typography.titleMedium)
                            Text(server.baseUrl, style = MaterialTheme.typography.bodySmall)
                            if (server.mtlsMode != MtlsMode.NONE.name) {
                                Text("mTLS: ${server.mtlsMode}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (server.isActive) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                )
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        container.appScope.launch(Dispatchers.IO) {
                                            val activated = container.activateServer(server)
                                            container.syncManager.startCatalogRefresh(activated, force = true)
                                        }
                                    },
                                ) {
                                    Text(stringResource(R.string.action_activate))
                                }
                            }
                            IconButton(
                                onClick = {
                                    container.appScope.launch(Dispatchers.IO) {
                                        container.removeServer(server.id)
                                        val updated = container.audioCacheManager.cachedBytes()
                                        withContext(Dispatchers.Main) {
                                            cacheBytes = updated
                                        }
                                    }
                                },
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null)
                            }
                        }
                    }
                    if (server.isActive) {
                        FilledTonalButton(
                            onClick = { onSyncAndOpenLibrary(server) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.action_sync),
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
        }

        item(key = "add_server", contentType = "add_server") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { addServerExpanded = !addServerExpanded }
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.action_add_server),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Icon(
                            imageVector = if (addServerExpanded) {
                                Icons.Default.ExpandLess
                            } else {
                                Icons.Default.ExpandMore
                            },
                            contentDescription = null,
                        )
                    }
                    AnimatedVisibility(visible = addServerExpanded) {
                        Column(
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            autoCorrectEnabled = false,
                            capitalization = KeyboardCapitalization.None,
                        ),
                        label = { Text(stringResource(R.string.label_server_url)) },
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            capitalization = KeyboardCapitalization.None,
                        ),
                        label = { Text(stringResource(R.string.label_username)) },
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = null,
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.label_password)) },
                    )

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = if (mtlsHintRequired) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (mtlsHintRequired) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = if (mtlsHintRequired) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
                                Text(
                                    text = stringResource(R.string.mtls_section_title),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                            Text(
                                text = stringResource(R.string.mtls_section_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MtlsMode.entries.forEach { mode ->
                                    val labelRes = when (mode) {
                                        MtlsMode.NONE -> R.string.mtls_mode_none
                                        MtlsMode.PKCS12 -> R.string.mtls_mode_pkcs12
                                        MtlsMode.KEYCHAIN -> R.string.mtls_mode_keychain
                                    }
                                    FilterChip(
                                        selected = mtlsMode == mode,
                                        onClick = {
                                            mtlsModeName = mode.name
                                            mtlsHintRequired = false
                                        },
                                        label = { Text(stringResource(labelRes), maxLines = 1) },
                                    )
                                }
                            }

                            if (mtlsMode == MtlsMode.PKCS12) {
                                OutlinedButton(
                                    onClick = { p12Picker.launch(arrayOf("application/x-pkcs12", "*/*")) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        if (certBytes != null) {
                                            stringResource(R.string.mtls_cert_loaded)
                                        } else {
                                            stringResource(R.string.mtls_pick_p12)
                                        },
                                    )
                                }
                                OutlinedTextField(
                                    value = certPassphrase,
                                    onValueChange = { certPassphrase = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    visualTransformation = if (certPassphraseVisible) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    trailingIcon = {
                                        IconButton(onClick = { certPassphraseVisible = !certPassphraseVisible }) {
                                            Icon(
                                                imageVector = if (certPassphraseVisible) {
                                                    Icons.Default.VisibilityOff
                                                } else {
                                                    Icons.Default.Visibility
                                                },
                                                contentDescription = null,
                                            )
                                        }
                                    },
                                    label = { Text(stringResource(R.string.mtls_passphrase)) },
                                )
                            } else if (mtlsMode == MtlsMode.KEYCHAIN) {
                                OutlinedButton(
                                    onClick = {
                                        val act = context as? Activity ?: return@OutlinedButton
                                        KeyChain.choosePrivateKeyAlias(
                                            act,
                                            { alias -> keyChainAlias = alias },
                                            null,
                                            null,
                                            null,
                                            -1,
                                            keyChainAlias,
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(keyChainAlias ?: stringResource(R.string.mtls_pick_keychain))
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                isWorking = true
                                statusMessage = null
                                statusIsError = false
                                mtlsHintRequired = false
                                val probe = MtlsHandshakeProbe()
                                var p12Copy: ByteArray? = null
                                var passphraseChars: CharArray? = null
                                try {
                                    val normalized = JellyfinApiClient.normalizeBaseUrl(serverUrl)
                                    val mtlsConfig = when (mtlsMode) {
                                        MtlsMode.NONE -> MtlsConfig.None
                                        MtlsMode.PKCS12 -> {
                                            val bytes = certBytes
                                                ?: error(context.getString(R.string.error_mtls_pick_p12_first))
                                            val copiedBytes = bytes.copyOf()
                                            val copiedChars = certPassphrase.toCharArray()
                                            p12Copy = copiedBytes
                                            passphraseChars = copiedChars
                                            MtlsConfig.Pkcs12(copiedBytes, copiedChars)
                                        }
                                        MtlsMode.KEYCHAIN -> {
                                            val alias = keyChainAlias
                                                ?: error(context.getString(R.string.error_mtls_pick_keychain_first))
                                            MtlsConfig.SystemKeyChain(alias)
                                        }
                                    }
                                    val client = withContext(Dispatchers.IO) {
                                        val deviceId = container.getDeviceId()
                                        MtlsSocketFactory.buildOkHttpClient(
                                            context = context,
                                            mtlsConfig = mtlsConfig,
                                            accessToken = null,
                                            deviceId = deviceId,
                                            baseUrl = normalized,
                                            handshakeProbe = probe,
                                        )
                                    }
                                    val info = JellyfinApiClient.fetchPublicInfo(
                                        client = client,
                                        baseUrl = normalized,
                                        handshakeProbe = probe,
                                        hasClientCert = mtlsMode != MtlsMode.NONE,
                                    )
                                    val auth = JellyfinApiClient.authenticateByName(client, normalized, username, password)
                                    val id = UUID.randomUUID().toString()
                                    val savedProfile = withContext(Dispatchers.IO + NonCancellable) {
                                        if (mtlsMode == MtlsMode.PKCS12 && p12Copy != null && passphraseChars != null) {
                                            container.certStore.savePkcs12(id, p12Copy!!, passphraseChars!!)
                                        }
                                        val encryptedToken = container.certStore.encryptToken(auth.accessToken)
                                        val profile = ServerProfileEntity(
                                            id = id,
                                            name = info.serverName,
                                            baseUrl = normalized,
                                            userId = auth.userId,
                                            username = auth.username,
                                            accessToken = encryptedToken,
                                            mtlsMode = mtlsMode.name,
                                            certRef = if (mtlsMode == MtlsMode.KEYCHAIN) keyChainAlias else id,
                                            isActive = true,
                                        )
                                        container.saveAndActivateServer(profile)
                                    }
                                    password = ""
                                    certPassphrase = ""
                                    certBytes?.fill(0)
                                    certBytes = null
                                    statusIsError = false
                                    mtlsHintRequired = false
                                    addServerExpanded = false
                                    statusMessage = null
                                    onShowMessage(context.getString(R.string.server_connected, info.serverName))
                                    onServerConnected(savedProfile)
                                } catch (e: MtlsRequiredException) {
                                    if (BuildConfig.DEBUG) {
                                        Log.e(
                                            "JelliteConnect",
                                            "mTLS error: reason=${e.reason} httpCode=${e.httpCode} " +
                                                "server=${e.serverHeader} tlsCertRequested=${e.tlsCertRequested} " +
                                                "issuers=${probe.requestedIssuers}",
                                            e,
                                        )
                                    } else {
                                        Log.e("JelliteConnect", "mTLS error: reason=${e.reason} httpCode=${e.httpCode}")
                                    }
                                    statusIsError = true
                                    mtlsHintRequired = true
                                    statusMessage = when {
                                        e.reason == MtlsErrorReason.CLIENT_CERT_REJECTED ->
                                            context.getString(R.string.error_mtls_rejected)
                                        e.httpCode != null ->
                                            context.getString(R.string.error_mtls_required_http, e.httpCode)
                                        else ->
                                            context.getString(R.string.error_mtls_required)
                                    }
                                } catch (e: Exception) {
                                    if (BuildConfig.DEBUG) {
                                        Log.e(
                                            "JelliteConnect",
                                            "Server connection failed: mtlsMode=$mtlsMode " +
                                                "tlsCertRequested=${probe.clientCertRequested}",
                                            e,
                                        )
                                    } else {
                                        Log.e("JelliteConnect", "Server connection failed: mtlsMode=$mtlsMode")
                                    }
                                    statusIsError = true
                                    statusMessage = if (MtlsSocketFactory.isPkcs12PassphraseError(e)) {
                                        context.getString(R.string.error_mtls_bad_passphrase)
                                    } else {
                                        e.message ?: context.getString(R.string.error_connection_generic)
                                    }
                                } finally {
                                    p12Copy?.fill(0)
                                    passphraseChars?.fill('\u0000')
                                    isWorking = false
                                }
                            }
                        },
                        enabled = !isWorking && serverUrl.isNotBlank() && username.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.action_connect))
                    }

                    statusMessage?.let { message ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.small,
                            color = if (statusIsError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = if (statusIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(message, style = MaterialTheme.typography.bodySmall)
                                if (mtlsHintRequired && mtlsMode == MtlsMode.NONE) {
                                    OutlinedButton(
                                        onClick = {
                                            mtlsModeName = MtlsMode.PKCS12.name
                                            mtlsHintRequired = false
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(R.string.action_enable_mtls_p12))
                                    }
                                }
                            }
                        }
                    }
                        }
                    }
                }
            }
        }

        item(key = "cache_settings", contentType = "cache_settings") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(stringResource(R.string.cache_title), style = MaterialTheme.typography.titleMedium)
                    val mb = String.format("%.1f MB", cacheBytes / 1024.0 / 1024.0)
                    Text(stringResource(R.string.cache_used, mb), style = MaterialTheme.typography.bodySmall)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(stringResource(R.string.offline_mode_title), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = stringResource(R.string.offline_mode_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.offlineMode,
                            onCheckedChange = { container.appScope.launch { container.settings.updateOfflineMode(it) } },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.cache_wifi_only))
                        Switch(
                            checked = settings.wifiOnlyPrefetch,
                            onCheckedChange = { scope.launch { container.settings.updateWifiOnlyPrefetch(it) } },
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 1, 3, 5, PlayerSettings.LOOKAHEAD_ALL).forEach { count ->
                            val chipLabel = if (count == PlayerSettings.LOOKAHEAD_ALL) {
                                stringResource(R.string.cache_lookahead_all)
                            } else {
                                "+$count"
                            }
                            FilterChip(
                                selected = settings.lookaheadCount == count,
                                onClick = { scope.launch { container.settings.updateLookaheadCount(count) } },
                                label = { Text(chipLabel, maxLines = 1) },
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    cacheBytes = withContext(Dispatchers.IO) {
                                        container.audioCacheManager.clearCache()
                                        container.audioCacheManager.cachedBytes()
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.cache_clear))
                        }
                        OutlinedButton(
                            onClick = {
                                container.appScope.launch {
                                    container.syncManager.clearAllLibraryCache()
                                }
                                onShowMessage(context.getString(R.string.cache_library_cleared))
                            },
                        ) {
                            Text(stringResource(R.string.cache_clear_library))
                        }
                    }
                }
            }
        }

        item(key = "rate_app", contentType = "rate_app") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { InAppReviewManager.openStoreListing(context) }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.StarRate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.action_rate_app),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Google Play",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
