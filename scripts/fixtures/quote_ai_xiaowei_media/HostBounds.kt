package com.tencent.mm.graphics

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.tencent.mm.vfs.z6

class e {
    companion object {
        @JvmStatic fun d(path: String, options: BitmapFactory.Options): Bitmap? {
            check(options.inJustDecodeBounds)
            val source = checkNotNull(z6.sources[path])
            options.outWidth = source.width
            options.outHeight = source.height
            return null
        }
    }
}
