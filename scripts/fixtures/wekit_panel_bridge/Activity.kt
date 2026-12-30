package android.app

import android.content.Context
import android.content.Intent
import java.io.File

open class Activity(directory: File = File(".")) : Context(directory) {
    var fixtureRequestCode = -1
    val isFinishing = false
    val isDestroyed = false
    open fun startActivityForResult(intent: Intent, requestCode: Int) { fixtureRequestCode = requestCode }
    open fun requestPermissions(permissions: Array<String>, requestCode: Int) = Unit
    companion object { const val RESULT_OK = -1 }
}
