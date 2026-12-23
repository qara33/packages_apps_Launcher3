/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.quickstep

import android.app.ActivityManager
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.RemoteException
import android.os.UserHandle
import android.util.Log
import android.view.View
import android.widget.Toast
import com.android.launcher3.R
import com.android.launcher3.logging.StatsLogManager.LauncherEvent
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.views.ActivityContext
import com.android.quickstep.views.DesktopTaskView
import com.android.quickstep.views.GroupedTaskView
import com.android.quickstep.views.RecentsViewContainer
import com.android.quickstep.views.RecentsViewContainer.containerFromContext
import com.android.quickstep.views.TaskView

/**
 * Represents a system shortcut that can be shown for a [TaskView]. Appears as a single entry in the
 * dropdown menu that shows up when you tap the app chip in Overview.
 */
interface TaskViewShortFactory {

    fun getShortcuts(
        container: RecentsViewContainer,
        taskView: TaskView,
    ): List<SystemShortcut<ActivityContext>>

    fun showForGroupedTask() = false

    fun showForDesktopTask() = false

    class RemoveTaskSystemShortcut(
        iconResId: Int,
        textResId: Int,
        container: RecentsViewContainer,
        private val taskView: TaskView,
    ) :
        SystemShortcut<ActivityContext>(
            iconResId,
            textResId,
            container,
            taskView.itemInfo,
            taskView,
        ) {
        override fun onClick(view: View) {
            val recentsView = taskView.recentsView ?: return
            dismissTaskMenuView()
            recentsView.dismissTaskView(taskView, /* removeTask= */ true)
            mTarget.statsLogManager
                .logger()
                .withItemInfo(taskView.itemInfo)
                .log(LauncherEvent.LAUNCHER_SYSTEM_SHORTCUT_CLOSE_APP_TAP)
        }
    }

    class KillTaskSystemShortcut(
        iconResId: Int,
        textResId: Int,
        container: RecentsViewContainer,
        private val taskView: TaskView,
        private val packageName: String,
    ) :
        SystemShortcut<ActivityContext>(
            iconResId,
            textResId,
            container,
            taskView.itemInfo,
            taskView,
        ) {
        override fun onClick(view: View) {
            val recentsView = taskView.recentsView
            val appContext = mTarget.asContext().applicationContext
            val userId = taskView.itemInfo.user?.identifier ?: UserHandle.myUserId()
            dismissTaskMenuView()
            recentsView?.dismissTaskView(taskView, /* removeTask= */ true)
            MODEL_EXECUTOR.execute {
                try {
                    ActivityManager.getService().forceStopPackage(packageName, userId)
                    MAIN_EXECUTOR.execute {
                        Toast.makeText(appContext, R.string.recents_app_killed, Toast.LENGTH_SHORT)
                            .show()
                    }
                } catch (e: Exception) {
                    if (e is RemoteException || e is SecurityException) {
                        Log.w("KillTaskShortcut", "Failed to force stop $packageName", e)
                    } else {
                        throw e
                    }
                }
            }
        }
    }

    companion object {
        /** Returns menu options associated with TaskView. */
        fun getEnabledShortcuts(taskView: TaskView) =
            TASK_VIEW_MENU_OPTIONS.filter {
                    taskView !is GroupedTaskView || it.showForGroupedTask()
                }
                .filter { taskView !is DesktopTaskView || it.showForDesktopTask() }
                .flatMap { it.getShortcuts(containerFromContext(taskView.context), taskView) }

        private val REMOVE_TASK: TaskViewShortFactory =
            object : TaskViewShortFactory {
                override fun getShortcuts(
                    container: RecentsViewContainer,
                    taskView: TaskView,
                ): List<SystemShortcut<ActivityContext>> {
                    val recentsView = taskView.recentsView ?: return emptyList()
                    if (!recentsView.canRemoveTaskView(taskView)) {
                        return emptyList()
                    }
                    return listOf<SystemShortcut<ActivityContext>>(
                        RemoveTaskSystemShortcut(
                            R.drawable.ic_remove_task_option,
                            R.string.recent_task_option_remove_task,
                            container,
                            taskView,
                        )
                    )
                }

                override fun showForGroupedTask() = true

                override fun showForDesktopTask() = true
            }

        private val KILL_TASK: TaskViewShortFactory =
            object : TaskViewShortFactory {
                override fun getShortcuts(
                    container: RecentsViewContainer,
                    taskView: TaskView,
                ): List<SystemShortcut<ActivityContext>> {
                    val pkg = taskView.itemInfo.targetComponent?.packageName ?: return emptyList()
                    val ctx = container.asContext()
                    if (pkg == ctx.packageName || pkg == "android" || pkg == "com.android.systemui") {
                        return emptyList()
                    }
                    val launcherApps = ctx.getSystemService(LauncherApps::class.java) ?: return emptyList()
                    val user = taskView.itemInfo.user ?: UserHandle.of(UserHandle.myUserId())
                    val ai =
                        try {
                            launcherApps.getApplicationInfo(pkg, 0, user)
                        } catch (_: PackageManager.NameNotFoundException) {
                            return emptyList()
                        } ?: return emptyList()
                    if (
                        (ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_PERSISTENT)) != 0
                    ) {
                        return emptyList()
                    }
                    return listOf(
                        KillTaskSystemShortcut(
                            R.drawable.ic_kill_app,
                            R.string.recent_task_option_kill_app,
                            container,
                            taskView,
                            pkg,
                        )
                    )
                }
            }

        private val TASK_VIEW_MENU_OPTIONS: Array<TaskViewShortFactory> =
            arrayOf(REMOVE_TASK, KILL_TASK)
    }
}
