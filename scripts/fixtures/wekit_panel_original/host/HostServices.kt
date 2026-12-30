// External host service boundaries only; no original model or UI lives here.
package t.mma.preferences

import android.content.Context
import android.content.SharedPreferences
import java.io.File

object HchatStorage {
    @JvmStatic fun preferences(context: Context, name: String): SharedPreferences = TODO("host preferences")
    @JvmStatic fun storageDir(context: Context): File = TODO("host storage")
}
