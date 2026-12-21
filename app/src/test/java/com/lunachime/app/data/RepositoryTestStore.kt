package com.lunachime.app.data

import android.content.Context
import android.util.AtomicFile
import java.io.File

internal fun resetRepository(context: Context) {
    resetRepositoryInstance()
    val device = context.applicationContext.createDeviceProtectedStorageContext()
    AtomicFile(File(device.filesDir, "lunachime.json")).delete()
}

// Simulate a fresh process without exposing a reset API in the app.
internal fun resetRepositoryInstance() {
    AppRepository::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
}
