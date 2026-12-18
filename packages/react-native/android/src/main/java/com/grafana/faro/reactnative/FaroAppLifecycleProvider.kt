package com.grafana.faro.reactnative

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

/**
 * Registers [FaroAppLifecycle] when the process starts, before `Application.onCreate` and before
 * any activity, so `android.app.state` starts at `created` and the first `foreground` is observed
 * when it happens. React Native creates the native module later, after the first activity started.
 *
 * It serves no data. Remove it with `tools:node="remove"` to register from the native module
 * instead; the starting state is then derived when the module starts.
 */
class FaroAppLifecycleProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        (context?.applicationContext as? Application)?.let { FaroAppLifecycle.register(it, beforeAnyActivity = true) }
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
