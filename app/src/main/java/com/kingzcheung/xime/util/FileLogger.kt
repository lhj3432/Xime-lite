package com.kingzcheung.xime.util

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.settings.SettingsPreferences
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

object FileLogger {
    private const val TAG = "FileLogger"
    private const val MAX_LOG_SIZE = 5 * 1024 * 1024
    private const val MAX_LOG_FILES = 10
    private const val QUEUE_CAPACITY = 4096
    
    @Volatile
    private var logFile: File? = null
    private var logsDir: File? = null
    private var isInitialized = false

    /** 调试日志总开关：控制 v/d/i 级写文件（日志查看器）。
     * 仅 Debug 构建生效；Release 构建 v/d/i 级完全不写文件，省磁盘 I/O。 */
    @Volatile
    private var verboseLoggingEnabled = true
    
    /**
     * 重复日志去重表：同一 tag+级别+首行内容 在 [DUPLICATE_WINDOW_MS] 内只落一次。
     *
     * 循环错误（如每次刷新都抛同一个异常）在 Release 里会把日志文件刷成几十 MB，
     * 既费 IO 又冲掉真正有用的记录；日志查看器的用途是排障，不是流水账。
     */
    private val recentLogKeys = object : java.util.LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > 128
    }
    private val dedupeLock = Any()

    /** 同一错误在 60 秒内重复出现时丢弃，落盘只保留第一条。 */
    private const val DUPLICATE_WINDOW_MS = 60_000L

    private fun shouldDropDuplicate(level: String, tag: String, message: String): Boolean {
        // 只对 W/E 做去重：v/d/i 在 Debug 下是排障主线，缺行会误导
        if (level != "W" && level != "E") return false
        val head = message.substringBefore('\n')
        val key = "$level|$tag|$head"
        val now = System.currentTimeMillis()
        synchronized(dedupeLock) {
            val last = recentLogKeys[key]
            if (last != null && now - last < DUPLICATE_WINDOW_MS) return true
            recentLogKeys[key] = now
            return false
        }
    }

    private val logQueue = LinkedBlockingQueue<String>(QUEUE_CAPACITY)
    @Volatile
    private var writer: BufferedWriter? = null
    private var running = false
    private val writeLock = Any()
    
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
    private val fileDateFormat = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
    
    fun init(context: Context) {
        if (isInitialized) return
        try {
            logsDir = File(context.filesDir, "logs")
            verboseLoggingEnabled = SettingsPreferences.isVerboseLoggingEnabled(context)

            // 这里不创建日志文件也不建目录：Release 构建只有 w/e 级才落盘，
            // 一切正常时不该在「日志」页留下空白文件，改为首次写盘时才懒创建。
            cleanOldLogs()
            cleanRimeLogs(context)
            cleanOrphanedLogs()
            
            running = true
            Thread({ flusherLoop() }, "log-flusher").also { it.isDaemon = true }.start()
            
            isInitialized = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize FileLogger", e)
        }
    }
    
    /** 当前正在写的日志文件（尚未写盘时为 null）；清理日志时不能删它，否则句柄空转、空间不释放。 */
    fun currentLogFile(): File? = logFile

    /** 懒打开当天日志文件（首次真正写盘时调用）；打开失败返回 null，调用方丢弃本批日志。 */
    private fun ensureWriter(): BufferedWriter? = synchronized(writeLock) {
        writer?.let { return it }
        val dir = logsDir ?: return null
        try {
            if (!dir.exists()) dir.mkdirs()
            var target = File(dir, "kime_${fileDateFormat.format(Date())}.log")
            if (target.exists() && target.length() > MAX_LOG_SIZE) {
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                target.renameTo(File(dir, "kime_$ts.log"))
                target = File(dir, "kime_${fileDateFormat.format(Date())}.log")
            }
            val opened = BufferedWriter(FileWriter(target, true))
            logFile = target
            writer = opened
            opened
        } catch (e: IOException) {
            Log.e(TAG, "Failed to open log file", e)
            null
        }
    }
    
    private fun flusherLoop() {
        val batch = ArrayList<String>(100)
        while (running) {
            try {
                batch.clear()
                batch.add(logQueue.take())
                logQueue.drainTo(batch, 99)

                val w = ensureWriter() ?: continue
                synchronized(writeLock) {
                    for (line in batch) {
                        w.write(line)
                    }
                    w.flush()
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (e: Exception) {
                Log.e(TAG, "Log flusher error", e)
            }
        }
    }
    
    fun isInitialized(): Boolean = isInitialized

    /** 运行时切换 verbose 文件日志（跨进程通过设置项/onStartInput 同步）。 */
    fun setVerboseLoggingEnabled(enabled: Boolean) {
        verboseLoggingEnabled = enabled
    }
    
    fun v(tag: String, message: String) {
        if (BuildConfig.DEBUG) Log.v(tag, message)
        if (BuildConfig.DEBUG && verboseLoggingEnabled) writeToFile("V", tag, message)
    }
    
    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) Log.d(tag, message)
        if (BuildConfig.DEBUG && verboseLoggingEnabled) writeToFile("D", tag, message)
    }
    
    fun i(tag: String, message: String) {
        if (BuildConfig.DEBUG) Log.i(tag, message)
        if (BuildConfig.DEBUG && verboseLoggingEnabled) writeToFile("I", tag, message)
    }
    
    fun w(tag: String, message: String, throwable: Throwable? = null) {
        Log.w(tag, message, throwable)
        val fullMessage = if (throwable != null) {
            "$message\n${throwable.stackTraceToString()}"
        } else {
            message
        }
        writeToFile("W", tag, fullMessage)
    }
    
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        Log.e(tag, message, throwable)
        val fullMessage = if (throwable != null) {
            "$message\n${throwable.stackTraceToString()}"
        } else {
            message
        }
        writeToFile("E", tag, fullMessage)
    }
    
    fun wtf(tag: String, message: String, throwable: Throwable? = null) {
        Log.wtf(tag, message, throwable)
        val fullMessage = if (throwable != null) {
            "$message\n${throwable.stackTraceToString()}"
        } else {
            message
        }
        writeToFile("F", tag, fullMessage)
    }
    
    private fun writeToFile(level: String, tag: String, message: String) {
        if (!isInitialized) return
        if (shouldDropDuplicate(level, tag, message)) return
        try {
            val timestamp = dateFormat.format(Date())
            val logLine = "$timestamp [$level] $tag: $message\n"
            logQueue.offer(logLine)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to queue log", e)
        }
    }
    
    private fun cleanOldLogs() {
        try {
            logsDir?.let { dir ->
                val logFiles = dir.listFiles()
                    ?.filter { it.name.startsWith("kime_") && it.name.endsWith(".log") }
                    ?.sortedByDescending { it.lastModified() }
                    ?: emptyList()
                
                if (logFiles.size > MAX_LOG_FILES) {
                    logFiles.drop(MAX_LOG_FILES).forEach { oldFile ->
                        oldFile.delete()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clean old logs", e)
        }
    }

    fun getCurrentLogFile(): File? = logFile
    
    fun getAllLogFiles(): List<File> {
        return logsDir?.listFiles()
            ?.filter { it.name.startsWith("kime_") && it.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }
    
    fun clearAllLogs() {
        try {
            // 先关掉当前 writer 再删文件，否则句柄仍指向已删除的 inode；
            // 清空后不再立即重建文件，等下次真正写盘时懒创建。
            synchronized(writeLock) {
                writer?.close()
            }
            writer = null
            logFile = null

            logsDir?.listFiles()
                ?.filter { it.name.startsWith("kime_") }
                ?.forEach { it.delete() }

            Log.i(TAG, "All logs cleared")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear logs", e)
        }
    }
    
    private fun cleanOrphanedLogs() {
        try {
            logsDir?.let { dir ->
                dir.listFiles()
                    ?.filter { it.name.endsWith(".log") && !it.name.startsWith("kime_") }
                    ?.forEach { file ->
                        if (file.length() > MAX_LOG_SIZE) {
                            file.delete()
                        }
                    }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clean orphaned logs", e)
        }
    }

    private fun cleanRimeLogs(context: Context) {
        try {
            val rimeLogDir = File(File(context.filesDir, "rime"), "logs")
            if (!rimeLogDir.exists()) return
            rimeLogDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".log") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(MAX_LOG_FILES)
                ?.forEach { file ->
                    file.delete()
                }
            rimeLogDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".log") && it.length() > MAX_LOG_SIZE }
                ?.forEach { file ->
                    file.delete()
                }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clean rime logs", e)
        }
    }

    fun reopenLogFile() {
        // 仅关闭旧句柄；新文件在下次写盘时懒创建，避免删完日志立刻冒出一个空白文件。
        try {
            synchronized(writeLock) {
                writer?.close()
            }
        } catch (e: IOException) {
            Log.e(TAG, "Failed to close log file", e)
        }
        writer = null
        logFile = null
    }

    fun flush() {
        writer?.flush()
    }

    /**
     * 同步把队列中尚未落盘的日志全部写出并 flush。
     * 崩溃处理器必须用这个而不是 [flush]：[flush] 只刷 writer，
     * 队列里的行仍依赖后台 flusher 线程，进程即将被杀时会丢失。
     */
    fun flushNow() {
        if (!isInitialized) return
        try {
            val batch = ArrayList<String>(logQueue.size)
            logQueue.drainTo(batch)
            val w = ensureWriter() ?: return
            synchronized(writeLock) {
                for (line in batch) {
                    w.write(line)
                }
                w.flush()
            }
        } catch (e: Exception) {
            Log.e(TAG, "flushNow failed", e)
        }
    }
}