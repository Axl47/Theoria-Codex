package com.theoriacodex.app.media

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val APP_LOCK_ENABLED_KEY = "enabled"

fun appLockPreferences(context: Context): SharedPreferences = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE)

fun appLockOn(context: Context): Boolean = appLockPreferences(context).getBoolean(APP_LOCK_ENABLED_KEY, false)

suspend fun appLockEnabled(context: Context): Boolean = withContext(Dispatchers.IO) { appLockOn(context) }
