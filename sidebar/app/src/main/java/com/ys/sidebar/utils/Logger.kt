/*
 * This file is part of Sui.
 *
 * Sui is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Sui is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Sui.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Copyright (c) 2021 Sui Contributors
 */
package com.ys.sidebar.utils

import android.util.Log

const val MAIN_TAG = "YSFreeformSidebar"

class Logger(tag: String) {
    private val tag = "$MAIN_TAG/$tag"

    private fun isLoggable(level: Int): Boolean =
        Log.isLoggable(MAIN_TAG, level) || Log.isLoggable(tag, level)

    private fun println(priority: Int, msg: String?) {
        if (isLoggable(priority)) {
            Log.println(priority, tag, msg ?: "null")
        }
    }

    fun d(msg: String?) = println(Log.DEBUG, msg)

    fun w(msg: String?) = println(Log.WARN, msg)

    fun e(msg: String?) = println(Log.ERROR, msg)

    fun e(msg: String, tr: Throwable?) {
        if (isLoggable(Log.ERROR)) {
            Log.println(Log.ERROR, tag, "$msg\n${Log.getStackTraceString(tr)}")
        }
    }
}
