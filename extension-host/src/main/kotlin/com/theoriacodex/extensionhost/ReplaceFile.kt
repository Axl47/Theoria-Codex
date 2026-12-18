package com.theoriacodex.extensionhost

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

fun File.replaceDurably(bytes: ByteArray) {
    parentFile?.mkdirs()
    val pending = File("$path.new")
    try {
        FileOutputStream(pending).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        Files.move(pending.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        pending.delete()
    }
}
