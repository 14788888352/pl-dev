package t.mma.preferences

import android.content.Context
import android.content.SharedPreferences

object HchatStorage {
    fun preferences(context: Context, name: String): SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
}
