package com.theoriacodex.app.update

fun StartupUpdateState.messageText(): String {
    return when (this) {
        StartupUpdateState.Checking -> "Checking for updates..."
        StartupUpdateState.NoUpdate -> "No update found"
        is StartupUpdateState.AwaitingUserChoice -> "Update available (${remote.tagName})"
        is StartupUpdateState.Downloading -> {
            val percentage = progress?.let { (it * 100f).toInt().coerceIn(0, 100) }
            if (percentage != null) "Downloading update... $percentage%"
            else "Downloading update..."
        }
        StartupUpdateState.Validating -> "Validating update..."
        StartupUpdateState.Installing -> "Opening installer..."
        is StartupUpdateState.Failed -> message
    }
}
