package com.lunachime.app.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmSoundLabelsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = "content://lunachime.test.documents/document/local%3A827337492ABC"

    @Test fun usesDocumentDisplayNameForOpaqueId() {
        ShadowContentResolver.registerProviderInternal("lunachime.test.documents", object : ContentProvider() {
            override fun onCreate() = true

            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ) = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                addRow(arrayOf("Morning bell.ogg"))
            }

            override fun getType(uri: Uri) = "audio/ogg"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        })

        assertEquals("Morning bell.ogg", resolveAlarmSoundLabel(context, audio))
    }

    @Test fun usesFriendlyFallbackWhenProviderMetadataIsUnavailable() {
        assertEquals("Selected audio", resolveAlarmSoundLabel(context, audio))
        assertEquals("Morning bell.ogg", resolveAlarmSoundLabel(context, "file:///audio/Morning%20bell.ogg"))
    }
}
