package org.cssnr.zipline.ui.upload

import android.widget.Button
import android.widget.ProgressBar
import androidx.core.view.isVisible

internal fun setUploadingState(
    button: Button?,
    progress: ProgressBar?,
    uploading: Boolean,
    label: CharSequence? = null,
) {
    if (button == null || progress == null) return
    button.isEnabled = !uploading
    button.alpha = if (uploading) 0.7f else 1.0f
    progress.isVisible = uploading
    if (label != null) {
        button.text = label
    }
}
