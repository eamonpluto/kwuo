package dev.kwuo.app

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.kwuo.sftp.client.LocalSftpClient
import dev.kwuo.sftp.client.SftpClient
import dev.kwuo.sftp.client.SshInteractionHandler
import dev.kwuo.sftp.client.SshjSftpClient
import dev.kwuo.sftp.config.KnownHostsStore
import dev.kwuo.sftp.config.SshConfigParser
import dev.kwuo.sftp.model.AuthPrompt
import dev.kwuo.sftp.model.AuthType
import dev.kwuo.sftp.model.ConflictPolicy
import dev.kwuo.sftp.model.ConnectionProfile
import dev.kwuo.sftp.model.HostKeyPrompt
import dev.kwuo.sftp.model.RemoteEntry
import dev.kwuo.sftp.model.TransferDirection
import dev.kwuo.sftp.model.TransferState
import dev.kwuo.sftp.model.TransferTask
import dev.kwuo.sftp.transfer.TransferQueue
import dev.kwuo.sftp.util.PathUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class SftpSortField { NAME, SIZE, MODIFIED, TYPE }

data class SftpTabState(
    val id: String,
    val label: String,
    val isLocal: Boolean,
    val profile: ConnectionProfile? = null,
    val currentPath: String,
    val entries: List<RemoteEntry> = emptyList(),
    val selectedPaths: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val isConnected: Boolean = false,
    val error: String? = null,
    val showHidden: Boolean = false,
    val filterQuery: String = "",
    val sortField: SftpSortField = SftpSortField.NAME,
    val sortAscending: Boolean = true,
) {
    val visibleEntries: List<RemoteEntry>
        get() {
            val q = filterQuery.trim().lowercase()
            val filtered = entries.filter { entry ->
                (showHidden || !entry.isHidden) &&
                    (q.isEmpty() || entry.name.lowercase().contains(q))
            }
            val comparator = when (sortField) {
                SftpSortField.NAME -> compareBy<RemoteEntry> { it.name.lowercase() }
                SftpSortField.SIZE -> compareBy<RemoteEntry> { it.sizeBytes }
                SftpSortField.MODIFIED -> compareBy<RemoteEntry> { it.modifiedAtMs }
                SftpSortField.TYPE -> compareBy<RemoteEntry> { it.name.substringAfterLast('.', "").lowercase() }
            }
            val dirFirst = compareByDescending<RemoteEntry> { it.isDirectory }
                .then(if (sortAscending) comparator else comparator.reversed())
            return filtered.sortedWith(dirFirst)
        }
}

data class SftpEditorState(
    val tabId: String,
    val path: String,
    val fileName: String,
    val content: String,
    val originalContent: String,
    val originalMtimeMs: Long,
    val isSaving: Boolean = false,
    val error: String? = null,
    val conflictWarning: String? = null,
) {
    val isDirty: Boolean get() = content != originalContent
}

data class PendingHostKeyRequest(
    val prompt: HostKeyPrompt,
    val deferred: CompletableDeferred<Boolean>,
)

data class PendingAuthRequest(
    val prompt: AuthPrompt,
    val deferred: CompletableDeferred<CharArray?>,
)

data class PendingConflictRequest(
    val task: TransferTask,
    val destPath: String,
    val deferred: CompletableDeferred<ConflictPolicy>,
)

/**
 * Owns pooled SFTP connections, multi-tab browser state, TransferQueue,
 * and non-secret Room persistence. Lives alongside [SessionService] so
 * browsing and transfers survive UI churn and screen-off.
 */
class SftpManager(context: Context) {
    private val appContext = context.applicationContext
    private val homeDir = appContext.filesDir
    private val sshDir = File(homeDir, ".ssh")
    private val knownHosts = KnownHostsStore(File(sshDir, "known_hosts"))
    private val dao = KwuoDatabase.getInstance(appContext).dao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val clients = ConcurrentHashMap<String, SftpClient>()
    private val conflictMutex = kotlinx.coroutines.sync.Mutex()

    private val _conflictPrompt = MutableStateFlow<PendingConflictRequest?>(null)
    val conflictPrompt: StateFlow<PendingConflictRequest?> = _conflictPrompt.asStateFlow()

    val transferQueue = TransferQueue(
        maxConcurrent = 2,
        scope = scope,
        onTaskChanged = { task ->
            scope.launch {
                runCatching {
                    dao.upsertSftpTransfer(
                        SftpTransferEntity(
                            id = task.id,
                            direction = task.direction.name,
                            fileName = task.fileName,
                            sourceLabel = redactTokenLabel(task.sourceLabel),
                            sourcePath = task.sourcePath,
                            destLabel = redactTokenLabel(task.destLabel),
                            destPath = task.destPath,
                            totalBytes = task.totalBytes,
                            transferredBytes = task.transferredBytes,
                            state = task.state.name,
                            error = task.error,
                            updatedAtMs = task.updatedAtMs,
                        )
                    )
                }
            }
        },
        onConflict = { task, destPath ->
            conflictMutex.lock()
            val deferred = CompletableDeferred<ConflictPolicy>()
            _conflictPrompt.value = PendingConflictRequest(task, destPath, deferred)
            try {
                deferred.await()
            } finally {
                _conflictPrompt.value = null
                conflictMutex.unlock()
            }
        },
    )

    private val _tabs = MutableStateFlow<List<SftpTabState>>(emptyList())
    val tabs: StateFlow<List<SftpTabState>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow<String?>(null)
    val activeTabId: StateFlow<String?> = _activeTabId.asStateFlow()

    private val _savedConnections = MutableStateFlow<List<ConnectionProfile>>(emptyList())
    val savedConnections: StateFlow<List<ConnectionProfile>> = _savedConnections.asStateFlow()

    private val _configHosts = MutableStateFlow<List<ConnectionProfile>>(emptyList())
    val configHosts: StateFlow<List<ConnectionProfile>> = _configHosts.asStateFlow()

    private val _hostKeyPrompt = MutableStateFlow<PendingHostKeyRequest?>(null)
    val hostKeyPrompt: StateFlow<PendingHostKeyRequest?> = _hostKeyPrompt.asStateFlow()

    private val _authPrompt = MutableStateFlow<PendingAuthRequest?>(null)
    val authPrompt: StateFlow<PendingAuthRequest?> = _authPrompt.asStateFlow()

    private val _editorState = MutableStateFlow<SftpEditorState?>(null)
    val editorState: StateFlow<SftpEditorState?> = _editorState.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    init {
        openLocalTab()
        refreshConnections()
        restoreTransfers()
    }

    private fun restoreTransfers() {
        scope.launch {
            val restored = runCatching {
                dao.getRecentSftpTransfers().map { entity ->
                    TransferTask(
                        id = entity.id,
                        direction = runCatching { TransferDirection.valueOf(entity.direction) }
                            .getOrDefault(TransferDirection.DOWNLOAD),
                        fileName = entity.fileName,
                        sourceLabel = entity.sourceLabel,
                        sourcePath = entity.sourcePath,
                        destLabel = entity.destLabel,
                        destPath = entity.destPath,
                        totalBytes = entity.totalBytes,
                        transferredBytes = entity.transferredBytes,
                        state = runCatching { TransferState.valueOf(entity.state) }
                            .getOrDefault(TransferState.PAUSED),
                        error = entity.error,
                        updatedAtMs = entity.updatedAtMs,
                    )
                }
            }.getOrDefault(emptyList())
            if (restored.isNotEmpty()) {
                transferQueue.restoreTasks(restored)
            }
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun refreshConnections() {
        scope.launch {
            val saved = runCatching {
                dao.getAllSftpConnections().map { entity ->
                    ConnectionProfile(
                        id = entity.id,
                        label = entity.label,
                        host = entity.host,
                        port = entity.port,
                        username = entity.username,
                        authType = runCatching { AuthType.valueOf(entity.authType) }.getOrDefault(AuthType.AGENT_OR_AUTO),
                        keyPath = entity.keyPath,
                        initialPath = entity.initialPath,
                        jumpHost = entity.jumpHost,
                        lastUsedAtMs = entity.lastUsedAtMs,
                    )
                }
            }.getOrDefault(emptyList())
            val fromConfig = SshConfigParser.parseFile(File(sshDir, "config"), homeDir.absolutePath)
            _savedConnections.value = saved
            _configHosts.value = fromConfig
        }
    }

    fun openLocalTab(): String {
        val existing = _tabs.value.firstOrNull { it.isLocal }
        if (existing != null) {
            _activeTabId.value = existing.id
            refreshTab(existing.id)
            return existing.id
        }
        val id = "local"
        clients[id] = LocalSftpClient(homeDir, label = "Local")
        val tab = SftpTabState(
            id = id,
            label = "Local",
            isLocal = true,
            currentPath = homeDir.absolutePath,
            isConnected = true,
        )
        _tabs.update { listOf(tab) + it }
        _activeTabId.value = id
        refreshTab(id)
        return id
    }

    fun connectAndOpenTab(rawProfile: ConnectionProfile): String {
        val merged = SshConfigParser.mergeWithConfig(rawProfile, _configHosts.value)
        val existing = _tabs.value.firstOrNull {
            !it.isLocal && it.profile?.host == merged.host &&
                it.profile.port == merged.port &&
                it.profile.username == merged.username
        }
        if (existing != null) {
            _activeTabId.value = existing.id
            if (!existing.isConnected) reconnectTab(existing.id)
            return existing.id
        }

        val id = "sftp-${UUID.randomUUID()}"
        val tab = SftpTabState(
            id = id,
            label = merged.label.ifBlank { merged.host },
            isLocal = false,
            profile = merged,
            currentPath = merged.initialPath.ifBlank { "." },
            isLoading = true,
            isConnected = false,
        )
        _tabs.update { it + tab }
        _activeTabId.value = id
        connectTabInternal(id, merged)
        return id
    }

    fun reconnectTab(tabId: String) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        if (tab.isLocal) {
            refreshTab(tabId)
            return
        }
        val profile = tab.profile ?: return
        connectTabInternal(tabId, profile)
    }

    private fun connectTabInternal(tabId: String, profile: ConnectionProfile) {
        updateTab(tabId) { it.copy(isLoading = true, error = null) }
        scope.launch {
            try {
                clients.remove(tabId)?.close()
                val interaction = object : SshInteractionHandler {
                    override fun confirmHostKey(prompt: HostKeyPrompt): Boolean = runBlocking {
                        val deferred = CompletableDeferred<Boolean>()
                        _hostKeyPrompt.value = PendingHostKeyRequest(prompt, deferred)
                        try {
                            deferred.await()
                        } finally {
                            _hostKeyPrompt.value = null
                        }
                    }

                    override fun promptAuth(prompt: AuthPrompt): CharArray? = runBlocking {
                        val deferred = CompletableDeferred<CharArray?>()
                        _authPrompt.value = PendingAuthRequest(prompt, deferred)
                        try {
                            deferred.await()
                        } finally {
                            _authPrompt.value = null
                        }
                    }
                }
                val client = SshjSftpClient(
                    profile = profile,
                    knownHosts = knownHosts,
                    interaction = interaction,
                    sshDir = sshDir,
                )
                client.connect()
                val resolvedPath = runCatching { client.realpath(profile.initialPath.ifBlank { "." }) }
                    .getOrDefault("/")
                val entries = client.list(resolvedPath)
                clients[tabId] = client

                // Persist non-secret connection metadata. Never store sessions that
                // authenticated via SSH "none" auth or look like a token-in-username.
                val isSecretUsername = client.authenticatedWithNone || isLikelyTokenUsername(profile.username)
                if (!isSecretUsername) {
                    val now = System.currentTimeMillis()
                    runCatching {
                        dao.upsertSftpConnection(
                            SftpConnectionEntity(
                                id = profile.id,
                                label = profile.label,
                                host = profile.host,
                                port = profile.port,
                                username = profile.username,
                                authType = profile.authType.name,
                                keyPath = profile.keyPath,
                                initialPath = resolvedPath,
                                jumpHost = profile.jumpHost,
                                lastUsedAtMs = now,
                            )
                        )
                    }
                    refreshConnections()
                }

                updateTab(tabId) {
                    it.copy(
                        currentPath = resolvedPath,
                        entries = entries,
                        isConnected = true,
                        isLoading = false,
                        error = null,
                        selectedPaths = emptySet(),
                    )
                }
            } catch (t: Throwable) {
                updateTab(tabId) {
                    it.copy(
                        isConnected = false,
                        isLoading = false,
                        error = friendlyError(t),
                    )
                }
            }
        }
    }

    fun answerHostKey(accept: Boolean) {
        _hostKeyPrompt.value?.deferred?.complete(accept)
    }

    fun answerAuth(secret: CharArray?) {
        _authPrompt.value?.deferred?.complete(secret)
    }

    fun answerConflict(policy: ConflictPolicy) {
        _conflictPrompt.value?.deferred?.complete(policy)
    }

    fun selectTab(tabId: String) {
        _activeTabId.value = tabId
    }

    fun closeTab(tabId: String) {
        if (tabId == "local") return
        clients.remove(tabId)?.close()
        _tabs.update { list -> list.filterNot { it.id == tabId } }
        if (_activeTabId.value == tabId) {
            _activeTabId.value = _tabs.value.firstOrNull()?.id
        }
    }

    fun refreshTab(tabId: String) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        val client = clients[tabId] ?: run {
            if (!tab.isLocal) updateTab(tabId) { it.copy(isConnected = false, error = "Disconnected") }
            return
        }
        updateTab(tabId) { it.copy(isLoading = true, error = null) }
        scope.launch {
            try {
                val entries = client.list(tab.currentPath)
                updateTab(tabId) { it.copy(entries = entries, isLoading = false, isConnected = true, error = null) }
            } catch (t: Throwable) {
                updateTab(tabId) { it.copy(isLoading = false, error = friendlyError(t)) }
            }
        }
    }

    fun navigateTo(tabId: String, path: String) {
        val client = clients[tabId] ?: return
        updateTab(tabId) { it.copy(isLoading = true, error = null, selectedPaths = emptySet()) }
        scope.launch {
            try {
                val norm = if (path.startsWith("/")) PathUtils.normalize(path) else client.realpath(path)
                val entries = client.list(norm)
                updateTab(tabId) {
                    it.copy(currentPath = norm, entries = entries, isLoading = false, error = null, selectedPaths = emptySet())
                }
            } catch (t: Throwable) {
                updateTab(tabId) { it.copy(isLoading = false, error = friendlyError(t)) }
            }
        }
    }

    fun navigateUp(tabId: String) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        val parent = PathUtils.parent(tab.currentPath)
        if (parent != tab.currentPath) navigateTo(tabId, parent)
    }

    fun toggleSelection(tabId: String, path: String) {
        updateTab(tabId) { tab ->
            val next = if (path in tab.selectedPaths) tab.selectedPaths - path else tab.selectedPaths + path
            tab.copy(selectedPaths = next)
        }
    }

    fun clearSelection(tabId: String) {
        updateTab(tabId) { it.copy(selectedPaths = emptySet()) }
    }

    fun toggleShowHidden(tabId: String) {
        updateTab(tabId) { it.copy(showHidden = !it.showHidden) }
    }

    fun setFilter(tabId: String, query: String) {
        updateTab(tabId) { it.copy(filterQuery = query) }
    }

    fun setSort(tabId: String, field: SftpSortField) {
        updateTab(tabId) { tab ->
            if (tab.sortField == field) tab.copy(sortAscending = !tab.sortAscending)
            else tab.copy(sortField = field, sortAscending = true)
        }
    }

    fun mkdir(tabId: String, folderName: String) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        val client = clients[tabId] ?: return
        val trimmed = folderName.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            runCatching {
                client.mkdir(PathUtils.join(tab.currentPath, trimmed))
                refreshTab(tabId)
                _statusMessage.value = "Created folder $trimmed"
            }.onFailure { _statusMessage.value = friendlyError(it) }
        }
    }

    fun createFile(tabId: String, fileName: String) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        val client = clients[tabId] ?: return
        val trimmed = fileName.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            runCatching {
                client.createEmptyFile(PathUtils.join(tab.currentPath, trimmed))
                refreshTab(tabId)
                _statusMessage.value = "Created file $trimmed"
            }.onFailure { _statusMessage.value = friendlyError(it) }
        }
    }

    fun rename(tabId: String, entry: RemoteEntry, newName: String) {
        val client = clients[tabId] ?: return
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed == entry.name) return
        val newPath = PathUtils.join(PathUtils.parent(entry.path), trimmed)
        scope.launch {
            runCatching {
                client.rename(entry.path, newPath)
                clearSelection(tabId)
                refreshTab(tabId)
                _statusMessage.value = "Renamed to $trimmed"
            }.onFailure { _statusMessage.value = friendlyError(it) }
        }
    }

    fun deleteEntries(tabId: String, entries: List<RemoteEntry>) {
        val client = clients[tabId] ?: return
        scope.launch {
            var deleted = 0
            var lastError: String? = null
            for (entry in entries) {
                runCatching {
                    // Symlinks are always unlinked, never recursively traversed.
                    if (entry.isDirectory && !entry.isSymlink) {
                        client.deleteDirectory(entry.path, recursive = true)
                    } else {
                        client.deleteFile(entry.path)
                    }
                    deleted++
                }.onFailure { lastError = friendlyError(it) }
            }
            clearSelection(tabId)
            refreshTab(tabId)
            _statusMessage.value = lastError ?: "Deleted $deleted item(s)"
        }
    }

    fun chmod(tabId: String, entries: List<RemoteEntry>, mode: Int, recursive: Boolean) {
        val client = clients[tabId] ?: return
        scope.launch {
            runCatching {
                entries.forEach { client.chmod(it.path, mode, recursive = recursive && it.isDirectory && !it.isSymlink) }
                clearSelection(tabId)
                refreshTab(tabId)
                _statusMessage.value = "Updated permissions to ${mode.toString(8).padStart(3, '0')}"
            }.onFailure { _statusMessage.value = friendlyError(it) }
        }
    }

    fun deleteSavedConnection(id: String) {
        scope.launch {
            runCatching { dao.deleteSftpConnection(id) }
            refreshConnections()
        }
    }

    // --- SAF Upload / Download ---

    fun uploadUris(tabId: String, uris: List<Uri>, conflictPolicy: ConflictPolicy = ConflictPolicy.ASK) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        val client = clients[tabId] ?: return
        for (uri in uris) {
            val (name, size) = queryDisplayNameAndSize(uri)
            val safeName = PathUtils.sanitizeLocalFileName(name)
            val destPath = PathUtils.join(tab.currentPath, safeName)
            transferQueue.enqueueStreamUpload(
                destClient = client,
                fileName = safeName,
                sourceLabel = "Android",
                sourcePath = uri.toString(),
                destPath = destPath,
                totalBytes = size,
                openInput = {
                    withContext(Dispatchers.IO) {
                        appContext.contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("Could not open selected file.")
                    }
                },
                conflictPolicy = conflictPolicy,
            )
        }
        _statusMessage.value = "Queued ${uris.size} upload(s)"
    }

    fun downloadEntriesToLocal(tabId: String, entries: List<RemoteEntry>, targetDir: File = File(homeDir, "Downloads")) {
        val client = clients[tabId] ?: return
        targetDir.mkdirs()
        for (entry in entries) {
            if (entry.isDirectory && !entry.isSymlink) continue
            val safeName = PathUtils.sanitizeLocalFileName(entry.name)
            val outFile = File(targetDir, safeName)
            transferQueue.enqueueStreamDownload(
                sourceClient = client,
                fileName = safeName,
                sourcePath = entry.path,
                destLabel = "Local",
                destPath = outFile.absolutePath,
                totalBytes = entry.sizeBytes,
                openOutput = { append ->
                    withContext(Dispatchers.IO) { FileOutputStream(outFile, append) }
                },
            )
        }
        clearSelection(tabId)
        _statusMessage.value = "Queued download to ${targetDir.name}/"
    }

    /**
     * Downloads selected files directly into a user-chosen SAF folder (OpenDocumentTree).
     * Reuses the interactive conflict prompt (Overwrite / Keep both / Skip) if a sibling
     * with the same display name already exists in the chosen folder.
     */
    fun downloadEntriesToTree(
        tabId: String,
        entries: List<RemoteEntry>,
        treeUri: Uri,
        conflictPolicy: ConflictPolicy = ConflictPolicy.ASK,
    ) {
        val client = clients[tabId] ?: return
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        var queued = 0
        for (entry in entries) {
            if (entry.isDirectory && !entry.isSymlink) continue
            val safeName = PathUtils.sanitizeLocalFileName(entry.name)
            transferQueue.enqueueStreamDownload(
                sourceClient = client,
                fileName = safeName,
                sourcePath = entry.path,
                destLabel = "Folder",
                destPath = "$parentDocId/$safeName",
                totalBytes = entry.sizeBytes,
                openOutput = { append ->
                    withContext(Dispatchers.IO) {
                        val existing = findTreeChild(childrenUri, safeName)
                        var targetName = safeName
                        var overwriteDocUri: Uri? = null
                        if (existing != null && !append) {
                            val effective = if (conflictPolicy == ConflictPolicy.ASK) {
                                conflictMutex.lock()
                                val deferred = CompletableDeferred<ConflictPolicy>()
                                val promptTask = TransferTask(
                                    id = "saf-${UUID.randomUUID()}",
                                    direction = TransferDirection.DOWNLOAD,
                                    fileName = safeName,
                                    sourceLabel = client.label,
                                    sourcePath = entry.path,
                                    destLabel = "Folder",
                                    destPath = "$parentDocId/$safeName",
                                    totalBytes = entry.sizeBytes,
                                    state = TransferState.AWAITING_CONFLICT,
                                )
                                _conflictPrompt.value = PendingConflictRequest(promptTask, "$parentDocId/$safeName", deferred)
                                try {
                                    deferred.await()
                                } finally {
                                    _conflictPrompt.value = null
                                    conflictMutex.unlock()
                                }
                            } else {
                                conflictPolicy
                            }
                            when (effective) {
                                ConflictPolicy.SKIP -> throw IllegalStateException("Skipped (file exists)")
                                ConflictPolicy.OVERWRITE -> overwriteDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existing)
                                ConflictPolicy.KEEP_BOTH, ConflictPolicy.ASK -> {
                                    val siblings = listTreeChildNames(childrenUri)
                                    targetName = PathUtils.uniqueSiblingName(safeName, siblings)
                                }
                            }
                        }
                        val docUri = overwriteDocUri ?: DocumentsContract.createDocument(
                            appContext.contentResolver,
                            parentDocUri,
                            "application/octet-stream",
                            targetName,
                        ) ?: throw IllegalStateException("Could not create $targetName in selected folder.")
                        val mode = if (append) "wa" else "wt"
                        appContext.contentResolver.openOutputStream(docUri, mode)
                            ?: throw IllegalStateException("Could not open $targetName for writing.")
                    }
                },
            )
            queued++
        }
        clearSelection(tabId)
        _statusMessage.value = "Queued $queued download(s) to selected folder"
    }

    private fun findTreeChild(childrenUri: Uri, displayName: String): String? {
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        return runCatching {
            appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0 && cursor.getString(nameIdx) == displayName && idIdx >= 0) {
                        return@use cursor.getString(idIdx)
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun listTreeChildNames(childrenUri: Uri): Set<String> {
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val names = mutableSetOf<String>()
        runCatching {
            appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.let(names::add)
                }
            }
        }
        return names
    }

    /**
     * Direct server-to-server streaming between two open tabs.
     */
    fun transferBetweenTabs(
        sourceTabId: String,
        destTabId: String,
        entries: List<RemoteEntry>,
        conflictPolicy: ConflictPolicy = ConflictPolicy.ASK,
    ) {
        val srcTab = _tabs.value.firstOrNull { it.id == sourceTabId } ?: return
        val dstTab = _tabs.value.firstOrNull { it.id == destTabId } ?: return
        val srcClient = clients[sourceTabId] ?: return
        val dstClient = clients[destTabId] ?: return
        val direction = when {
            srcTab.isLocal && !dstTab.isLocal -> TransferDirection.UPLOAD
            !srcTab.isLocal && dstTab.isLocal -> TransferDirection.DOWNLOAD
            srcTab.isLocal && dstTab.isLocal -> TransferDirection.LOCAL_COPY
            else -> TransferDirection.SERVER_TO_SERVER
        }
        var count = 0
        for (entry in entries) {
            if (entry.isDirectory && !entry.isSymlink) continue
            val dstPath = PathUtils.join(dstTab.currentPath, entry.name)
            transferQueue.enqueueClientToClient(
                sourceClient = srcClient,
                destClient = dstClient,
                fileName = entry.name,
                sourcePath = entry.path,
                destPath = dstPath,
                totalBytes = entry.sizeBytes,
                direction = direction,
                conflictPolicy = conflictPolicy,
            )
            count++
        }
        clearSelection(sourceTabId)
        _statusMessage.value = "Queued $count transfer(s) to ${dstTab.label}"
    }

    // --- Built-in Text Editor ---

    fun openFileInEditor(tabId: String, entry: RemoteEntry) {
        val client = clients[tabId] ?: return
        scope.launch {
            runCatching {
                val (text, freshEntry) = client.readTextFile(entry.path)
                _editorState.value = SftpEditorState(
                    tabId = tabId,
                    path = entry.path,
                    fileName = entry.name,
                    content = text,
                    originalContent = text,
                    originalMtimeMs = freshEntry.modifiedAtMs,
                )
            }.onFailure { _statusMessage.value = friendlyError(it) }
        }
    }

    fun updateEditorContent(newContent: String) {
        _editorState.update { it?.copy(content = newContent, conflictWarning = null) }
    }

    fun saveEditor(forceOverwrite: Boolean = false) {
        val state = _editorState.value ?: return
        val client = clients[state.tabId] ?: return
        _editorState.update { it?.copy(isSaving = true, error = null) }
        scope.launch {
            try {
                if (!forceOverwrite && state.originalMtimeMs > 0L) {
                    val current = runCatching { client.lstat(state.path) }.getOrNull()
                    if (current != null && current.modifiedAtMs != state.originalMtimeMs) {
                        _editorState.update {
                            it?.copy(
                                isSaving = false,
                                conflictWarning = "This file changed on the server since you opened it. Tap Overwrite to save anyway.",
                            )
                        }
                        return@launch
                    }
                }
                val saved = client.writeTextFile(state.path, state.content)
                _editorState.update {
                    it?.copy(
                        originalContent = state.content,
                        originalMtimeMs = saved.modifiedAtMs,
                        isSaving = false,
                        conflictWarning = null,
                    )
                }
                refreshTab(state.tabId)
                _statusMessage.value = "Saved ${state.fileName}"
            } catch (t: Throwable) {
                _editorState.update { it?.copy(isSaving = false, error = friendlyError(t)) }
            }
        }
    }

    fun closeEditor() {
        _editorState.value = null
    }

    fun closeAll() {
        clients.values.forEach { runCatching { it.close() } }
        clients.clear()
        scope.cancel()
    }

    private fun updateTab(tabId: String, transform: (SftpTabState) -> SftpTabState) {
        _tabs.update { list -> list.map { if (it.id == tabId) transform(it) else it } }
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = "upload.bin"
        var size = -1L
        runCatching {
            appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun friendlyError(t: Throwable): String {
        val msg = t.message.orEmpty()
        return when {
            msg.contains("Permission denied", ignoreCase = true) || msg.contains("EACCES", ignoreCase = true) ->
                "Permission denied"
            msg.contains("No such file", ignoreCase = true) ->
                "File or directory not found"
            msg.contains("Auth fail", ignoreCase = true) || msg.contains("Exhausted available authentication", ignoreCase = true) ->
                "Authentication failed — check username, key, or password"
            msg.contains("Connection refused", ignoreCase = true) ->
                "Connection refused by server"
            msg.contains("UnknownHost", ignoreCase = true) || msg.contains("Unable to resolve host", ignoreCase = true) ->
                "Could not resolve hostname"
            msg.isNotBlank() -> msg
            else -> t::class.simpleName ?: "Unknown SFTP error"
        }
    }

    private fun isLikelyTokenUsername(username: String): Boolean {
        if (username.length < 20) return false
        if (username.any { it.isWhitespace() }) return false
        val hasLetter = username.any { it.isLetter() }
        val hasDigit = username.any { it.isDigit() }
        return hasLetter && hasDigit
    }

    private fun redactTokenLabel(label: String): String {
        val at = label.lastIndexOf('@')
        if (at <= 0) return label
        val user = label.substring(0, at)
        return if (isLikelyTokenUsername(user)) {
            "***@${label.substring(at + 1)}"
        } else {
            label
        }
    }
}
