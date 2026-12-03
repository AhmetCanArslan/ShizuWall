package com.arslan.shizuwall.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.arslan.shizuwall.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class HelperActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.helper_message)
            .setCancelable(false)
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .show()
    }
}
