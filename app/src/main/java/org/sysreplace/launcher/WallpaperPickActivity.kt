package org.sysreplace.launcher

import android.app.Activity
import android.app.WallpaperManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * Wallpaper > "Picture from files": asks for a picture (Files, a gallery, any file manager), then hands it to
 * Android's crop-and-set screen; without one, sets the picture directly (Android centres and crops it).
 */
class WallpaperPickActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val pick = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        // Android 14 answers a plain "pick an image" with its photo picker only. File managers (Files and others) are
        // offered by name too, so a picture can come from any folder.
        val fileApps = packageManager.queryIntentActivities(Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), 0)
            .map { it.activityInfo }.filter { "documentsui" !in it.packageName && it.packageName != packageName }
            .map { Intent(pick).setClassName(it.packageName, it.name) }
        val chooser = Intent.createChooser(pick, getString(R.string.pick_wallpaper))
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, fileApps.toTypedArray())
        if (runCatching { startActivityForResult(chooser, 1) }.isFailure) finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == 1 && resultCode == RESULT_OK && uri != null) set(uri)
        finish()
    }

    private fun set(uri: Uri) {
        val wm = WallpaperManager.getInstance(this)
        val crop = runCatching { wm.getCropAndSetWallpaperIntent(uri) }.getOrNull()
        if (crop != null && runCatching { startActivity(crop.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.isSuccess) return
        val ok = runCatching { contentResolver.openInputStream(uri)!!.use { wm.setStream(it) } }.isSuccess
        Toast.makeText(this, if (ok) "Wallpaper set" else "Couldn't use this picture", Toast.LENGTH_SHORT).show()
    }
}
