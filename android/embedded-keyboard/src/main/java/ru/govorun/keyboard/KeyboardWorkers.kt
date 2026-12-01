// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** CPU-heavy dictionary work must yield to the IME, host editor and rendering threads. */
object KeyboardWorkers {
    fun single(name: String, priority: Int = Process.THREAD_PRIORITY_BACKGROUND): ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(priority)
            task.run()
        }, name)
    }
}
