package com.orbit.launcher.screenshot

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

/**
 * Fallback transparent activity used when MANAGE_MEDIA isn't granted yet
 * so Android can prompt the user once to approve deleting the screenshot after copying it.
 */
class ScreenshotDeleteActivity : AppCompatActivity() {

    private val deleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        Toast.makeText(
            this,
            if (result.resultCode == Activity.RESULT_OK) "Screenshot copied & deleted" else "Screenshot copied",
            Toast.LENGTH_SHORT
        ).show()
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = intent.getStringExtra(ScreenshotActionReceiver.EXTRA_URI)
        val uri = raw?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (uri == null) {
            finish()
            return
        }

        val launched = runCatching {
            val pi = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
            deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            true
        }.getOrDefault(false)

        if (!launched) {
            Toast.makeText(this, "Screenshot copied", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
