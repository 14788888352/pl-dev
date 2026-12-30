package t.mma.preferences

import android.content.Context
import android.content.FixturePreferences
import android.content.SharedPreferences
import java.io.File

object HchatStorage {
    var fixturePreferences = FixturePreferences()
    @JvmStatic fun preferences(context: Context, name: String): SharedPreferences = fixturePreferences
    @JvmStatic fun storageDir(context: Context): File = context.filesDir
}
