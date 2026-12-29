package dev.kwuo.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kwuo.sftp.model.AuthPromptKind
import dev.kwuo.sftp.model.AuthType
import dev.kwuo.sftp.model.ConflictPolicy
import dev.kwuo.sftp.model.ConnectionProfile
import dev.kwuo.sftp.model.RemoteEntry
import dev.kwuo.sftp.model.TransferDirection
import dev.kwuo.sftp.model.TransferState
import dev.kwuo.sftp.model.TransferTask
import dev.kwuo.sftp.util.HumanSize
import dev.kwuo.sftp.util.PosixMode
import dev.kwuo.sftp.util.ShellQuote
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SftpScreen(
    manager: SftpManager,
    onClose: () -> Unit,
    onInsertInChat: (String) -> Unit,
    onOpenTermCommand: (String) -> Unit,
) {
    val tabs by manager.tabs.collectAsState()
    val activeTabId by manager.activeTabId.collectAsState()
    val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
    val transfers by manager.transferQueue.tasks.collectAsState()
    val savedConnections by manager.savedConnections.collectAsState()
    val configHosts by manager.configHosts.collectAsState()
    val hostKeyReq by manager.hostKeyPrompt.collectAsState()
    val authReq by manager.authPrompt.collectAsState()
    val conflictReq by manager.conflictPrompt.collectAsState()
    val editorState by manager.editorState.collectAsState()
    val statusMsg by manager.statusMessage.collectAsState()

    val clipboard = LocalClipboardManager.current

    var showConnectDialog by remember { mutableStateOf(false) }
    var showTransfersDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<RemoteEntry?>(null) }
    var deleteTargets by remember { mutableStateOf<List<RemoteEntry>?>(null) }
    var chmodTargets by remember { mutableStateOf<List<RemoteEntry>?>(null) }
    var transferTargets by remember { mutableStateOf<List<RemoteEntry>?>(null) }
    var pendingDownloadEntries by remember { mutableStateOf<List<RemoteEntry>?>(null) }

    val uploadPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val tabId = activeTab?.id
        if (tabId != null && uris.isNotEmpty()) {
            manager.uploadUris(tabId, uris)
        }
    }

    val downloadTreePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val tabId = activeTab?.id
        val entries = pendingDownloadEntries
        pendingDownloadEntries = null
        if (tabId != null && treeUri != null && !entries.isNullOrEmpty()) {
            manager.downloadEntriesToTree(tabId, entries, treeUri)
        }
    }

    val activeTransferCount = transfers.count {
        it.state == TransferState.RUNNING || it.state == TransferState.QUEUED || it.state == TransferState.PAUSED
    }

    // If built-in text editor is open, render it full-screen inside SFTP
    val currentEditor = editorState
    if (currentEditor != null) {
        SftpEditorView(
            state = currentEditor,
            onContentChange = manager::updateEditorContent,
            onSave = { force -> manager.saveEditor(forceOverwrite = force) },
            onTailInTerm = {
                onOpenTermCommand("tail -f ${ShellQuote.quote(currentEditor.path)}")
            },
            onClose = manager::closeEditor,
        )
        return
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .clickable { onClose() },
                    ) {
                        androidx.compose.foundation.Image(
                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_header_back),
                            contentDescription = "Back to chat",
                            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Text(
                        text = "Files · SFTP",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .clickable { showTransfersDialog = true },
                    ) {
                        androidx.compose.foundation.Image(
                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_header_queue),
                            contentDescription = if (activeTransferCount > 0) "Transfer queue ($activeTransferCount active)" else "Transfer queue",
                            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
                            modifier = Modifier.size(17.dp),
                        )
                        if (activeTransferCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                }
            }
        }

        // Tab strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val isSelected = tab.id == activeTab?.id
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = if (isSelected) BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant) else null,
                    modifier = Modifier.clickable { manager.selectTab(tab.id) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (tab.isLocal) "Local" else tab.label,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp),
                        )
                        if (!tab.isLocal) {
                            Text(
                                text = "×",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { manager.closeTab(tab.id) },
                            )
                        }
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.clickable { showConnectDialog = true },
            ) {
                Text(
                    text = "+",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        if (activeTab != null) {
            // Breadcrumbs + Up
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { manager.navigateUp(activeTab.id) }) {
                    Text("↑", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                BreadcrumbRow(
                    path = activeTab.currentPath,
                    onNavigate = { target -> manager.navigateTo(activeTab.id, target) },
                    modifier = Modifier.weight(1f),
                )
            }

            // Action toolbar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SftpActionIconButton(
                    iconRes = R.drawable.ic_action_upload,
                    contentDescription = "Upload file",
                    enabled = activeTab.isConnected,
                    onClick = { uploadPicker.launch(arrayOf("*/*")) },
                )
                SftpActionIconButton(
                    iconRes = R.drawable.ic_action_folder_add,
                    contentDescription = "New folder",
                    enabled = activeTab.isConnected,
                    onClick = { showNewFolderDialog = true },
                )
                SftpActionIconButton(
                    iconRes = R.drawable.ic_action_file_add,
                    contentDescription = "New file",
                    enabled = activeTab.isConnected,
                    onClick = { showNewFileDialog = true },
                )
                SftpActionIconButton(
                    iconRes = R.drawable.ic_action_eye,
                    contentDescription = if (activeTab.showHidden) "Hide dotfiles" else "Show dotfiles",
                    active = activeTab.showHidden,
                    onClick = { manager.toggleShowHidden(activeTab.id) },
                )
                Box {
                    SftpActionIconButton(
                        iconRes = R.drawable.ic_action_sort,
                        contentDescription = "Sort: ${activeTab.sortField.name.lowercase()}",
                        onClick = { showSortMenu = true },
                    )
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        SftpSortField.entries.forEach { field ->
                            DropdownMenuItem(
                                text = { Text(field.name.lowercase().replaceFirstChar { it.uppercase() }) },
                                onClick = {
                                    manager.setSort(activeTab.id, field)
                                    showSortMenu = false
                                },
                            )
                        }
                    }
                }
                SftpActionIconButton(
                    iconRes = R.drawable.ic_action_refresh,
                    contentDescription = "Refresh",
                    onClick = { manager.refreshTab(activeTab.id) },
                )
                if (!activeTab.isLocal && activeTab.isConnected) {
                    SftpActionIconButton(
                        iconRes = R.drawable.ic_header_term,
                        contentDescription = "Open terminal here",
                        onClick = { onOpenTermCommand("cd ${ShellQuote.quote(activeTab.currentPath)}") },
                    )
                }
            }

            // Modern soft filter bar
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(R.drawable.ic_header_search),
                        contentDescription = null,
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier = Modifier.size(16.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (activeTab.filterQuery.isEmpty()) {
                            Text(
                                text = "Filter files in this folder…",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            )
                        }
                        androidx.compose.foundation.text.BasicTextField(
                            value = activeTab.filterQuery,
                            onValueChange = { manager.setFilter(activeTab.id, it) },
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 13.sp,
                            ),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (activeTab.filterQuery.isNotEmpty()) {
                        Text(
                            text = "×",
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { manager.setFilter(activeTab.id, "") },
                        )
                    }
                }
            }

            // Multi-select action bar
            val selectedEntries = activeTab.entries.filter { it.path in activeTab.selectedPaths }
            if (selectedEntries.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${selectedEntries.size} selected",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                        TextButton(
                            onClick = { manager.downloadEntriesToLocal(activeTab.id, selectedEntries) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Download", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = {
                                pendingDownloadEntries = selectedEntries
                                downloadTreePicker.launch(null)
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Save selected files to a chosen folder" },
                        ) {
                            Text("Save to…", fontSize = 12.sp)
                        }
                        if (tabs.size > 1) {
                            TextButton(onClick = { transferTargets = selectedEntries }) {
                                Text("Transfer to…", fontSize = 12.sp)
                            }
                        }
                        if (selectedEntries.size == 1) {
                            TextButton(onClick = { renameTarget = selectedEntries.first() }) {
                                Text("Rename", fontSize = 12.sp)
                            }
                        }
                        TextButton(onClick = { chmodTargets = selectedEntries }) {
                            Text("chmod", fontSize = 12.sp)
                        }
                        TextButton(onClick = {
                            val raw = selectedEntries.joinToString("\n") { it.path }
                            clipboard.setText(AnnotatedString(raw))
                        }) {
                            Text("Copy path", fontSize = 12.sp)
                        }
                        TextButton(onClick = {
                            val quoted = ShellQuote.joinQuoted(selectedEntries.map { it.path })
                            onInsertInChat(quoted)
                            onClose()
                        }) {
                            Text("Insert in Chat", fontSize = 12.sp)
                        }
                        TextButton(onClick = { deleteTargets = selectedEntries }) {
                            Text("Delete", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        }
                        TextButton(onClick = { manager.clearSelection(activeTab.id) }) {
                            Text("Clear", fontSize = 12.sp)
                        }
                    }
                }
            }

            // Status banner
            if (statusMsg != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { manager.clearStatusMessage() },
                ) {
                    Text(
                        text = "$statusMsg  (tap to dismiss)",
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Error / reconnect banner
            if (activeTab.error != null) {
                Surface(
                    color = Color(0xFFFFEAEA),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = activeTab.error,
                            color = Color(0xFF901E1E),
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (!activeTab.isLocal) {
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = { manager.reconnectTab(activeTab.id) }) {
                                Text("Reconnect", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // Main file list
            if (activeTab.isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                val visible = activeTab.visibleEntries
                if (visible.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (activeTab.filterQuery.isNotBlank()) "No files match your filter" else "Empty folder",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(visible, key = { it.path }) { entry ->
                            val selected = entry.path in activeTab.selectedPaths
                            SftpEntryRow(
                                entry = entry,
                                isSelected = selected,
                                onToggleSelect = { manager.toggleSelection(activeTab.id, entry.path) },
                                onOpen = {
                                    if (entry.isDirectory) {
                                        manager.navigateTo(activeTab.id, entry.path)
                                    } else {
                                        manager.openFileInEditor(activeTab.id, entry)
                                    }
                                },
                            )
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
    }

    // --- Dialogs & Kwuo-native verification/auth cards ---

    if (showConnectDialog) {
        SftpConnectDialog(
            saved = savedConnections,
            sshConfig = configHosts,
            onConnect = { profile ->
                showConnectDialog = false
                manager.connectAndOpenTab(profile)
            },
            onDeleteSaved = manager::deleteSavedConnection,
            onDismiss = { showConnectDialog = false },
        )
    }

    if (showTransfersDialog) {
        SftpTransfersDialog(
            tasks = transfers,
            onPause = manager.transferQueue::pause,
            onResume = manager.transferQueue::resume,
            onCancel = manager.transferQueue::cancel,
            onRetry = manager.transferQueue::retry,
            onClearFinished = manager.transferQueue::clearFinished,
            onDismiss = { showTransfersDialog = false },
        )
    }

    if (showNewFolderDialog && activeTab != null) {
        SimpleInputDialog(
            title = "New folder",
            placeholder = "folder-name",
            confirmLabel = "Create",
            onConfirm = { name ->
                manager.mkdir(activeTab.id, name)
                showNewFolderDialog = false
            },
            onDismiss = { showNewFolderDialog = false },
        )
    }

    if (showNewFileDialog && activeTab != null) {
        SimpleInputDialog(
            title = "New file",
            placeholder = "config.yml",
            confirmLabel = "Create",
            onConfirm = { name ->
                manager.createFile(activeTab.id, name)
                showNewFileDialog = false
            },
            onDismiss = { showNewFileDialog = false },
        )
    }

    renameTarget?.let { target ->
        if (activeTab != null) {
            SimpleInputDialog(
                title = "Rename",
                initialValue = target.name,
                placeholder = "new-name",
                confirmLabel = "Rename",
                onConfirm = { name ->
                    manager.rename(activeTab.id, target, name)
                    renameTarget = null
                },
                onDismiss = { renameTarget = null },
            )
        }
    }

    deleteTargets?.let { targets ->
        if (activeTab != null) {
            AlertDialog(
                onDismissRequest = { deleteTargets = null },
                title = { Text("Delete ${targets.size} item(s)?") },
                text = {
                    Text(
                        "This permanently removes the selected item(s) from ${activeTab.label}:\n" +
                            targets.take(5).joinToString("\n") { "• ${it.name}" } +
                            if (targets.size > 5) "\n…and ${targets.size - 5} more" else "",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            manager.deleteEntries(activeTab.id, targets)
                            deleteTargets = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) { Text("Delete") }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTargets = null }) { Text("Cancel") }
                },
            )
        }
    }

    chmodTargets?.let { targets ->
        if (activeTab != null) {
            ChmodDialog(
                initialMode = targets.first().mode,
                hasDirectory = targets.any { it.isDirectory && !it.isSymlink },
                onApply = { mode, recursive ->
                    manager.chmod(activeTab.id, targets, mode, recursive)
                    chmodTargets = null
                },
                onDismiss = { chmodTargets = null },
            )
        }
    }

    transferTargets?.let { targets ->
        if (activeTab != null) {
            val otherTabs = tabs.filter { it.id != activeTab.id && it.isConnected }
            AlertDialog(
                onDismissRequest = { transferTargets = null },
                title = { Text("Transfer ${targets.size} item(s) to…") },
                text = {
                    if (otherTabs.isEmpty()) {
                        Text("Open another SFTP or Local tab first.")
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            otherTabs.forEach { dest ->
                                OutlinedButton(
                                    onClick = {
                                        manager.transferBetweenTabs(activeTab.id, dest.id, targets)
                                        transferTargets = null
                                        showTransfersDialog = true
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("${dest.label}  (${dest.currentPath})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { transferTargets = null }) { Text("Cancel") } },
            )
        }
    }

    // Kwuo-native Host Key Verification Card
    hostKeyReq?.let { req ->
        val p = req.prompt
        AlertDialog(
            onDismissRequest = { manager.answerHostKey(false) },
            containerColor = if (p.isMismatch) Color(0xFFFFECEC) else Color(0xFFFAF3E3),
            title = {
                Text(
                    if (p.isMismatch) "HOST KEY CHANGED" else "Verify host key",
                    color = if (p.isMismatch) Color(0xFF9C1D1D) else Color(0xFF6B4F12),
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (p.isMismatch) {
                            "Warning: The server key for ${p.host}:${p.port} does NOT match known_hosts. Connection is blocked for safety."
                        } else {
                            "The authenticity of '${p.host}:${p.port}' can't be established.\n${p.algorithm} key fingerprint:"
                        },
                        fontSize = 13.sp,
                    )
                    Text(p.sha256Fingerprint, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (p.isMismatch && p.expectedFingerprint != null) {
                        Text("Expected: ${p.expectedFingerprint}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                if (!p.isMismatch) {
                    Button(
                        onClick = { manager.answerHostKey(true) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F7A3E)),
                    ) { Text("Trust & Connect") }
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { manager.answerHostKey(false) }) {
                    Text(if (p.isMismatch) "Close" else "Cancel")
                }
            },
        )
    }

    // Secret-safe Auth Dialog (never persisted or logged)
    authReq?.let { req ->
        var secret by remember(req) { mutableStateOf("") }
        val isPassword = req.prompt.kind == AuthPromptKind.PASSWORD || req.prompt.kind == AuthPromptKind.KEY_PASSPHRASE
        AlertDialog(
            onDismissRequest = {
                secret = ""
                manager.answerAuth(null)
            },
            title = { Text(req.prompt.host) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(req.prompt.message, fontSize = 13.sp)
                    OutlinedTextField(
                        value = secret,
                        onValueChange = { secret = it },
                        singleLine = true,
                        visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text,
                            autoCorrect = false,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Not saved or logged.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val chars = secret.toCharArray()
                    secret = ""
                    manager.answerAuth(chars)
                }) { Text("Continue") }
            },
            dismissButton = {
                TextButton(onClick = {
                    secret = ""
                    manager.answerAuth(null)
                }) { Text("Cancel") }
            },
        )
    }
    conflictReq?.let { req ->
        AlertDialog(
            onDismissRequest = { manager.answerConflict(ConflictPolicy.SKIP) },
            title = { Text("File already exists") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = req.task.fileName,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = req.destPath,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Choose how to handle this conflict:",
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { manager.answerConflict(ConflictPolicy.KEEP_BOTH) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Keep both files by renaming" },
                    ) { Text("Keep both") }
                    Button(
                        onClick = { manager.answerConflict(ConflictPolicy.OVERWRITE) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Overwrite existing file" },
                    ) { Text("Overwrite") }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { manager.answerConflict(ConflictPolicy.SKIP) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "Skip this file transfer" },
                ) { Text("Skip") }
            },
        )
    }
}

@Composable
private fun BreadcrumbRow(
    path: String,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val segments = path.split('/').filter { it.isNotEmpty() }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "/",
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clickable { onNavigate("/") }
                .heightIn(min = 48.dp)
                .padding(horizontal = 6.dp, vertical = 12.dp)
                .semantics { contentDescription = "Navigate to root directory" },
        )
        var acc = ""
        segments.forEach { seg ->
            acc += "/$seg"
            val target = acc
            Text(
                text = seg,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                modifier = Modifier
                    .clickable { onNavigate(target) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 4.dp, vertical = 12.dp)
                    .semantics { contentDescription = "Navigate to $target" },
            )
            Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
    }
}

@Composable
private fun SftpEntryRow(
    entry: RemoteEntry,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onOpen: () -> Unit,
) {
    val dateFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color.Transparent)
            .clickable(onClick = onOpen)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggleSelect),
        ) {
            Surface(
                shape = RoundedCornerShape(5.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.size(18.dp),
            ) {
                if (isSelected) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "✓",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = when {
                entry.isSymlink -> "↪"
                entry.isDirectory -> "📁"
                else -> "📄"
            },
            fontSize = 18.sp,
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name + if (entry.isSymlink && entry.symlinkTarget != null) " → ${entry.symlinkTarget}" else "",
                fontSize = 14.sp,
                fontWeight = if (entry.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = PosixMode.format(entry.mode, entry.isDirectory, entry.isSymlink),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = if (entry.isDirectory) "—" else HumanSize.format(entry.sizeBytes),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (entry.modifiedAtMs > 0) dateFmt.format(Date(entry.modifiedAtMs)) else "",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SftpEditorView(
    state: SftpEditorState,
    onContentChange: (String) -> Unit,
    onSave: (forceOverwrite: Boolean) -> Unit,
    onTailInTerm: () -> Unit,
    onClose: () -> Unit,
) {
    var wordWrap by remember { mutableStateOf(true) }
    var showFindBar by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var currentMatchIndex by remember { mutableStateOf(0) }
    val isLargeFile = remember(state.content.length) { state.content.length > 256 * 1024 }
    var fieldValue by remember(state.path) { mutableStateOf(TextFieldValue(state.content)) }
    if (fieldValue.text != state.content) {
        fieldValue = fieldValue.copy(text = state.content)
    }

    val requestClose: () -> Unit = {
        if (state.isDirty) showDiscardDialog = true else onClose()
    }

    val matchRanges = remember(state.content, findQuery) {
        if (findQuery.isEmpty()) emptyList()
        else {
            val out = mutableListOf<IntRange>()
            var from = 0
            while (from < state.content.length) {
                val idx = state.content.indexOf(findQuery, startIndex = from, ignoreCase = true)
                if (idx < 0) break
                out += idx until (idx + findQuery.length)
                from = idx + findQuery.length.coerceAtLeast(1)
            }
            out
        }
    }
    if (matchRanges.isNotEmpty() && currentMatchIndex >= matchRanges.size) {
        currentMatchIndex = 0
    }

    val jumpToMatch: (Int) -> Unit = { idx ->
        if (matchRanges.isNotEmpty()) {
            val wrapped = ((idx % matchRanges.size) + matchRanges.size) % matchRanges.size
            currentMatchIndex = wrapped
            val range = matchRanges[wrapped]
            fieldValue = fieldValue.copy(selection = TextRange(range.first, range.last + 1))
        }
    }

    val lines = remember(state.content) { state.content.split('\n') }
    val gutterText = remember(lines.size) {
        (1..lines.size).joinToString("\n")
    }
    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()

    Surface(
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.fileName + if (state.isDirty) " •" else "",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.path,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showFindBar = !showFindBar },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Toggle find in file" },
                        ) { Text("Find", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = { wordWrap = !wordWrap },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = if (wordWrap) "Disable word wrap" else "Enable word wrap"
                                },
                        ) { Text(if (wordWrap) "Wrap" else "No wrap", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = onTailInTerm,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Tail file in terminal" },
                        ) { Text("Tail", fontSize = 12.sp) }
                        Button(
                            onClick = { onSave(false) },
                            enabled = state.isDirty && !state.isSaving,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(if (state.isSaving) "Saving…" else "Save", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = requestClose,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Close editor" },
                        ) { Text("Close", fontSize = 12.sp) }
                    }
                }
                if (showFindBar) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedTextField(
                            value = findQuery,
                            onValueChange = {
                                findQuery = it
                                currentMatchIndex = 0
                            },
                            placeholder = { Text("Find in file…", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { contentDescription = "Find in file query" },
                        )
                        Text(
                            text = if (matchRanges.isEmpty()) "0" else "${currentMatchIndex + 1}/${matchRanges.size}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { jumpToMatch(currentMatchIndex - 1) },
                            enabled = matchRanges.isNotEmpty(),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Previous match" },
                        ) { Text("Prev", fontSize = 12.sp) }
                        TextButton(
                            onClick = { jumpToMatch(currentMatchIndex + 1) },
                            enabled = matchRanges.isNotEmpty(),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Next match" },
                        ) { Text("Next", fontSize = 12.sp) }
                        TextButton(
                            onClick = {
                                showFindBar = false
                                findQuery = ""
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Close find bar" },
                        ) { Text("Done", fontSize = 12.sp) }
                    }
                }
            }
        }
        if (state.conflictWarning != null) {
            Surface(color = Color(0xFFFFF3CD), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(state.conflictWarning, fontSize = 12.sp, color = Color(0xFF6B4F12), modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(true) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Overwrite", fontSize = 12.sp) }
                }
            }
        }
        if (isLargeFile) {
            Surface(color = Color(0xFFFFF3CD), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Large file (${state.content.length / 1024} KB). Editing may feel slow; use Tail for live logs.",
                        fontSize = 12.sp,
                        color = Color(0xFF6B4F12),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = onTailInTerm,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Tail", fontSize = 12.sp) }
                }
            }
        }
        if (state.error != null) {
            Text(
                state.error,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(verticalScroll)
                .padding(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = gutterText,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier
                    .padding(end = 8.dp, top = 16.dp)
                    .semantics { contentDescription = "Line numbers" },
            )
            val editorModifier = if (wordWrap) {
                Modifier.weight(1f)
            } else {
                Modifier
                    .weight(1f)
                    .horizontalScroll(horizontalScroll)
            }
            OutlinedTextField(
                value = fieldValue,
                onValueChange = { updated ->
                    fieldValue = updated
                    if (updated.text != state.content) {
                        onContentChange(updated.text)
                    }
                },
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                ),
                modifier = editorModifier.semantics {
                    contentDescription = "File editor for ${state.fileName}"
                },
            )
        }
    }
    }
    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard unsaved changes?") },
            text = { Text("You have unsaved edits in ${state.fileName}.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardDialog = false
                        onClose()
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "Discard unsaved changes and close editor" },
                ) { Text("Discard") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardDialog = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "Keep editing" },
                ) { Text("Keep editing") }
            },
        )
    }
}

@Composable
private fun SftpConnectDialog(
    saved: List<ConnectionProfile>,
    sshConfig: List<ConnectionProfile>,
    onConnect: (ConnectionProfile) -> Unit,
    onDeleteSaved: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("22") }
    var username by remember { mutableStateOf("") }
    var keyPath by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect via SFTP") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("Host") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("User") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = port, onValueChange = { port = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.width(84.dp))
                }
                OutlinedTextField(value = keyPath, onValueChange = { keyPath = it }, label = { Text("Key path (optional)") }, singleLine = true)

                if (saved.isNotEmpty()) {
                    Text("Recent", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    saved.take(3).forEach { profile ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onConnect(profile) }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${profile.username}@${profile.host}:${profile.port}", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("×", fontSize = 14.sp, modifier = Modifier.clickable { onDeleteSaved(profile.id) }.padding(horizontal = 6.dp))
                        }
                    }
                }
                if (sshConfig.isNotEmpty()) {
                    Text("From ~/.ssh/config", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    sshConfig.take(4).forEach { profile ->
                        Text(
                            text = "${profile.label} (${profile.host})",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onConnect(profile) }
                                .padding(vertical = 3.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = host.isNotBlank(),
                onClick = {
                    val p = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22
                    val cleanHost = host.trim()
                    val cleanUser = username.trim()
                    val cleanKey = keyPath.trim().ifBlank { null }
                    onConnect(
                        ConnectionProfile(
                            id = "manual:${cleanUser.ifBlank { "default" }}@$cleanHost:$p",
                            label = if (cleanUser.isNotBlank()) "$cleanUser@$cleanHost" else cleanHost,
                            host = cleanHost,
                            port = p,
                            username = cleanUser,
                            authType = if (cleanKey != null) AuthType.KEY else AuthType.AGENT_OR_AUTO,
                            keyPath = cleanKey,
                        )
                    )
                },
            ) { Text("Connect") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SftpTransfersDialog(
    tasks: List<TransferTask>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    onClearFinished: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Transfers")
                if (tasks.isNotEmpty()) {
                    TextButton(onClick = onClearFinished) { Text("Clear done", fontSize = 12.sp) }
                }
            }
        },
        text = {
            if (tasks.isEmpty()) {
                Text("No transfers yet.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(tasks, key = { it.id }) { task ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val arrow = when (task.direction) {
                                    TransferDirection.UPLOAD -> "↑"
                                    TransferDirection.DOWNLOAD -> "↓"
                                    TransferDirection.SERVER_TO_SERVER -> "⇄"
                                    TransferDirection.LOCAL_COPY -> "⧉"
                                }
                                Text("$arrow ${task.fileName}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${task.sourceLabel} → ${task.destLabel} · ${task.state.name.lowercase()}",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val frac = task.progressFraction
                                if (task.state == TransferState.RUNNING) {
                                    if (frac != null) LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                Text(
                                    "${HumanSize.format(task.transferredBytes)} / ${HumanSize.format(task.totalBytes)}" +
                                        if (task.speedBytesPerSec > 0) " · ${HumanSize.formatSpeed(task.speedBytesPerSec)}" else "" +
                                            if (task.etaSeconds != null) " · ${HumanSize.formatEta(task.etaSeconds)}" else "",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                                task.error?.let { err ->
                                    Text(err, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (task.state == TransferState.RUNNING) {
                                        TextButton(onClick = { onPause(task.id) }) { Text("Pause", fontSize = 11.sp) }
                                    }
                                    if (task.state == TransferState.PAUSED) {
                                        TextButton(onClick = { onResume(task.id) }) { Text("Resume", fontSize = 11.sp) }
                                    }
                                    if (task.state == TransferState.FAILED || task.state == TransferState.CANCELLED) {
                                        TextButton(onClick = { onRetry(task.id) }) { Text("Retry", fontSize = 11.sp) }
                                    }
                                    if (task.state == TransferState.RUNNING || task.state == TransferState.QUEUED || task.state == TransferState.PAUSED) {
                                        TextButton(onClick = { onCancel(task.id) }) { Text("Cancel", fontSize = 11.sp) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ChmodDialog(
    initialMode: Int,
    hasDirectory: Boolean,
    onApply: (mode: Int, recursive: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var octal by remember { mutableStateOf(PosixMode.toOctalString(initialMode)) }
    var recursive by remember { mutableStateOf(false) }
    val parsed = PosixMode.parseOctal(octal)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change permissions (chmod)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = octal,
                    onValueChange = { octal = it.filter { ch -> ch in '0'..'7' }.take(4) },
                    label = { Text("Octal mode (e.g. 644, 755)") },
                    singleLine = true,
                )
                if (parsed != null) {
                    Text(
                        PosixMode.format(parsed),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                    )
                }
                if (hasDirectory) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = recursive, onCheckedChange = { recursive = it })
                        Text("Apply recursively to folders", fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = parsed != null,
                onClick = { parsed?.let { onApply(it, recursive) } },
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SimpleInputDialog(
    title: String,
    initialValue: String = "",
    placeholder: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                placeholder = { Text(placeholder) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                enabled = value.isNotBlank(),
                onClick = { onConfirm(value) },
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SftpActionIconButton(
    @androidx.annotation.DrawableRes iconRes: Int,
    contentDescription: String,
    enabled: Boolean = true,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
        active -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val bg = when {
        active -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(iconRes),
            contentDescription = contentDescription,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint),
            modifier = Modifier.size(18.dp),
        )
    }
}
