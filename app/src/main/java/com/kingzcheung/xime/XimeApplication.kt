package com.kingzcheung.xime

import android.app.Application
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.kingzcheung.xime.data.InstalledItemStore
import com.kingzcheung.xime.util.FileLogger
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class XimeApplication : Application(), ImageLoaderFactory {

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(16 * 1024 * 1024)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_cache"))
                    .maxSizeBytes(32L * 1024 * 1024)
                    .build()
            }
            .build()
    }
    
    /**
     * Android 17 的应用内存限制器会以 MemoryLimiter 名义结束进程，输入法常驻进程被杀
     * 表现为「键盘莫名消失」。这里把最近几次退出原因写进日志，方便用户反馈时定位。
     */
    private fun logMemoryLimitExits() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            val am = getSystemService(android.app.ActivityManager::class.java) ?: return
            am.getHistoricalProcessExitReasons(packageName, 0, 5).forEach { e ->
                val desc = e.description ?: ""
                if (e.reason == 17 || desc.contains("MemoryLimiter")) {
                    FileLogger.w(
                        TAG,
                        "进程疑似被内存限制器结束: reason=${e.reason} desc=$desc ts=${e.timestamp}"
                    )
                }
            }
        }
    }

    companion object {
        private const val TAG = "XimeApplication"

        /** 进程级实例：供 [com.kingzcheung.xime.i18n.UiText] 在未显式初始化时兜底取词。 */
        @Volatile
        internal var instance: XimeApplication? = null
            private set
    }
    
    private val applicationScope = CoroutineScope(Dispatchers.IO)
    
    override fun onCreate() {
        super.onCreate()
        instance = this
        com.kingzcheung.xime.i18n.UiText.init(
            com.kingzcheung.xime.settings.AppLocale.wrap(this)
        )
        // 系统语言/区域变化时刷新全局取词 Context（界面由 Activity/IME 自行重建）
        registerComponentCallbacks(object : android.content.ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
                com.kingzcheung.xime.i18n.UiText.init(
                    com.kingzcheung.xime.settings.AppLocale.wrap(this@XimeApplication)
                )
            }

            override fun onLowMemory() = Unit
        })

        FileLogger.init(this)
        logMemoryLimitExits()
        AppFonts.initialize(this)
        // 键盘配置预热：IME 服务启动时通常已装载，避免在 onStartInput 前同步解析 xime.yaml。
        applicationScope.launch {
            runCatching { KeysConfigHelper.ensureConfigLoaded(this@XimeApplication) }
        }
        // 安装元数据（方案包/方案/模型版本）预热：首次访问不在引擎初始化线程上同步读库
        Thread {
            runCatching { InstalledItemStore.warmUp(this) }
        }.start()
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                // 带上进程名：应用与输入法是两个进程，崩溃归属只有这里能区分
                val procName = runCatching { getProcessName() }.getOrNull() ?: "?"
                FileLogger.e(
                    "CrashHandler",
                    "Uncaught exception on thread: ${thread.name} (process=$procName)",
                    throwable
                )
                FileLogger.flushNow()
            } catch (_: Exception) {
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }

        // 从 xime.yaml 加载配色方案
        KeyboardThemes.initFromConfig(this)

        // 从 xime.yaml 的 style 读取默认主题和显示模式
        // color_scheme 可指定 dynamic（Material You 动态配色，仅 Android 12+，
        // 低版本 getThemeById 自动回退到内置配色）
        SettingsPreferences.defaultKeyboardTheme = KeysConfigHelper.loadDefaultThemeId(this)
        SettingsPreferences.defaultDarkMode = KeysConfigHelper.loadDefaultDarkMode(this)

        preInitializeRimeEngine()
    }
    
    private fun preInitializeRimeEngine() {
        // 只在主进程开引擎：其它进程（如系统调用导致的重新 attach）若也开，会抢不到
        // userdb 的 LOCK 并触发 RepairDB，把主进程正在写的 log 归档进 lost/，学习数据丢失
        if (getProcessName() != packageName || RimeEngine.isInitialized()) {
            return
        }
        
        applicationScope.launch {
            try {
                val (userDataDir, sharedDataDir) = RimeConfigHelper.initializeRimeDataAsync(this@XimeApplication)
                val engine = RimeEngine.getInstance()
                engine.initialize(userDataDir, sharedDataDir)

                // 冷启动自检：每进程一次，无改动时立即返回；首次安装/产物缺失时
                // 内部自动升级为 fullCheck 维护。与输入法服务共享 deploymentLock，
                // 不会重复触发编译。
                RimeConfigHelper.ensureDeployment(this@XimeApplication)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to pre-initialize Rime engine", e)
            }
        }
    }
}