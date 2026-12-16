package com.example.minicpm_v_demo

import android.content.Context
import java.io.File

/** Keep the standalone app's existing files in place. Isolate the SDK's install/rollback root. */
internal val Context.miniCpmRoot: File
    get() = if (BuildConfig.MINICPM_EMBEDDED) File(filesDir, "minicpm_faster") else filesDir
