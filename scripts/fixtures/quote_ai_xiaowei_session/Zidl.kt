package com.tencent.wechat.zidl2

import de.robv.android.xposed.Hooks
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import t.mma.hooks.items.quoteai.xiaowei.Host

open class ZidlBaseCaller {
    @JvmField var nativeHandler = 42L
    @JvmField var zidlIdentity = "owned-observer"
    @JvmField var zidlSvrIdentity = "owned-server"
}
class ZidlObjHolder2(val value: ZidlBaseCaller)
object ZidlUtil {
    @JvmStatic fun javaObjToJni2(value: ZidlBaseCaller) = ZidlObjHolder2(value)
}
interface ZidlStubCreator
class DestructorThread {
    open class Destructor(value: Any) : WeakReference<Any>(value, ReferenceQueue<Any>())
    class DestructorList {
        companion object {
            @JvmStatic fun drop(value: Destructor) {
                val method = DestructorList::class.java.getDeclaredMethod("drop", Destructor::class.java)
                Hooks.run(method, null, arrayOf(value)) {
                    if (Host.dropThrows) throw IllegalStateException("synthetic drop failure")
                    Host.events.add("drop"); value.clear(); null
                }
            }
        }
    }
}
