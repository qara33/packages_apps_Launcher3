/*
 * Copyright (C) 2022 Project Kaleidoscope
 *               2024-2026 crDroid Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.quickstep.views

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import com.android.internal.util.MemInfoReader
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import java.io.BufferedReader
import java.io.FileReader
import java.lang.ref.WeakReference
import java.util.Locale

class MemInfoView(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {

    private val activityManager =
        context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val memInfo = ActivityManager.MemoryInfo()
    private val memInfoReader = MemInfoReader()
    private val totalResult: String = formatTotalMemory()
    private val memInfoText: String = context.resources.getString(R.string.meminfo_text)

    @Volatile private var monitorHandler: Handler? = null
    private val worker = MemoryWorker(this)

    init {
        setOnClickListener {
            try {
                val intent = Intent(Intent.ACTION_MAIN).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    setClassName(
                        "com.android.settings",
                        "com.android.settings.Settings\$RunningServicesActivity",
                    )
                }
                context.startActivity(intent)
            } catch (_: RuntimeException) {
                // Ignore if Running Services activity is unavailable.
            }
        }
    }

    override fun setVisibility(visibility: Int) {
        val target =
            if (visibility == View.VISIBLE && !LauncherPrefs.RECENTS_MEMINFO.get(context)) {
                View.GONE
            } else {
                visibility
            }
        super.setVisibility(target)
        if (target == View.VISIBLE) {
            startMemoryMonitoring()
        } else {
            stopMemoryMonitoring()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && LauncherPrefs.RECENTS_MEMINFO.get(context)) {
            startMemoryMonitoring()
        } else {
            stopMemoryMonitoring()
        }
    }

    override fun onDetachedFromWindow() {
        stopMemoryMonitoring()
        super.onDetachedFromWindow()
    }

    private fun formatTotalMemory(): String {
        activityManager.getMemoryInfo(memInfo)
        val totalGB = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        return "${roundToNearestKnownRamSize(totalGB)} GB"
    }

    private fun roundToNearestKnownRamSize(memoryGB: Double): Int {
        val knownSizes = intArrayOf(1, 2, 3, 4, 6, 8, 10, 12, 16, 32, 48, 64)
        if (memoryGB <= 0) return 1
        for (size in knownSizes) {
            if (memoryGB <= size) return size
        }
        return knownSizes.last()
    }

    private fun getZramSize(): Long {
        if (!LauncherPrefs.RECENTS_MEMINFO_ZRAM.get(context)) return 0L
        var zramSize = 0L
        try {
            BufferedReader(FileReader("/sys/block/zram0/disksize")).use { reader ->
                reader.readLine()?.trim()?.let { zramSize = it.toLong() }
            }
        } catch (_: Exception) {
            // Fall through to /proc/swaps fallback.
        }
        if (zramSize == 0L) {
            try {
                BufferedReader(FileReader("/proc/swaps")).use { reader ->
                    reader.forEachLine { rawLine ->
                        if (rawLine.contains("zram0")) {
                            val parts = rawLine.trim().split(Regex("\\s+"))
                            if (parts.size > 2) {
                                zramSize = parts[2].toLong() * 1024L
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                return 0L
            }
        }
        return zramSize
    }

    private fun getTotalBackgroundMemory(): Long {
        val runningProcesses = activityManager.runningAppProcesses ?: return 0L
        if (runningProcesses.isEmpty()) return 0L
        val pids = IntArray(runningProcesses.size) { runningProcesses[it].pid }
        val memoryInfos = activityManager.getProcessMemoryInfo(pids) ?: return 0L
        val count = minOf(memoryInfos.size, runningProcesses.size)
        var total = 0L
        for (i in 0 until count) {
            if (runningProcesses[i].importance ==
                ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND
            ) {
                total += memoryInfos[i].totalPss.toLong() * 1024L
            }
        }
        return total
    }

    private fun startMemoryMonitoring() {
        if (monitorHandler == null) {
            monitorHandler = MODEL_EXECUTOR.handler
            monitorHandler?.post(worker)
        }
    }

    private fun stopMemoryMonitoring() {
        monitorHandler?.removeCallbacks(worker)
        monitorHandler = null
    }

    private class MemoryWorker(view: MemInfoView) : Runnable {
        private val viewRef = WeakReference(view)

        override fun run() {
            val view = viewRef.get() ?: return
            if (view.monitorHandler == null) return

            view.memInfoReader.readMemInfo()
            val freeMemory =
                view.memInfoReader.freeSize +
                    view.memInfoReader.cachedSize +
                    view.getTotalBackgroundMemory()
            val zramSize = view.getZramSize()

            val availResult = Formatter.formatShortFileSize(view.context, freeMemory)
            val label =
                if (zramSize > 0) {
                    val zramResult = Formatter.formatShortFileSize(view.context, zramSize)
                    String.format(
                        Locale.getDefault(),
                        view.memInfoText,
                        availResult,
                        "${view.totalResult} + $zramResult",
                    )
                } else {
                    String.format(
                        Locale.getDefault(),
                        view.memInfoText,
                        availResult,
                        view.totalResult,
                    )
                }

            MAIN_EXECUTOR.handler.post { view.text = label }

            view.monitorHandler?.let {
                it.removeCallbacks(this)
                it.postDelayed(this, REFRESH_INTERVAL_MS)
            }
        }
    }

    companion object {
        private const val REFRESH_INTERVAL_MS = 3000L
    }
}
