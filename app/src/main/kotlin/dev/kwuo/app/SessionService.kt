package dev.kwuo.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dev.kwuo.session.BlockStatus
import dev.kwuo.session.CommandBlock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Foreground service owning the Kwuo session state and command execution
 * so sessions survive screen rotation and app switching (SPEC §4.4, §7).
 */
class SessionService : Service() {

    inner class LocalBinder : Binder() {
        val service: SessionService get() = this@SessionService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: SessionStore

    private val _cwd = MutableStateFlow("")
    val cwd: StateFlow<String> = _cwd.asStateFlow()

    private val _blocks = MutableStateFlow<List<CommandBlock>>(emptyList())
    val blocks: StateFlow<List<CommandBlock>> = _blocks.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        store = SessionStore(applicationContext)
        val restored = store.load()
        _cwd.value = restored.cwd
        _blocks.value = restored.blocks
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Session active"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun executeCommand(cmd: String) {
        val id = "b-${System.currentTimeMillis()}"
        val currentCwd = _cwd.value.ifBlank { filesDir.absolutePath }
        val newBlock = CommandBlock(
            id = id,
            command = cmd,
            cwd = currentCwd,
            output = "",
            status = BlockStatus.RUNNING,
        )
        _blocks.value = _blocks.value + newBlock
        persist()
        updateNotification("Running: $cmd")

        scope.launch {
            val (exitCode, output) = withContext(Dispatchers.IO) {
                runCatching {
                    val proc = ProcessBuilder("/system/bin/sh", "-c", cmd)
                        .directory(File(currentCwd))
                        .redirectErrorStream(true)
                        .start()
                    val text = proc.inputStream.bufferedReader().readText()
                    val code = proc.waitFor()
                    code to text.trimEnd()
                }.getOrElse { e ->
                    127 to (e.message ?: "Failed to execute command")
                }
            }
            val status = when (exitCode) {
                0 -> BlockStatus.SUCCEEDED
                130, 143 -> BlockStatus.STOPPED
                else -> BlockStatus.FAILED
            }
            _blocks.value = _blocks.value.map {
                if (it.id == id) it.copy(output = output, status = status, exitCode = exitCode) else it
            }
            persist()
            updateNotification("Session active")
        }
    }

    private fun persist() {
        val snapshotCwd = _cwd.value
        val snapshotBlocks = _blocks.value
        scope.launch(Dispatchers.IO) {
            store.save(snapshotCwd, snapshotBlocks)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Kwuo sessions",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps Kwuo shell sessions alive in the background"
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Kwuo")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        persist()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "kwuo_session_channel"
        const val NOTIFICATION_ID = 1001
    }
}
