package t.mma.hooks.items.chatinputmenu

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import t.mma.ui.miuix.VoiceForwardMiuixDialog as Dialog

/** Only the module boundary is doubled; the input-menu runtime remains production. */
internal class TiantianMusicModuleSession private constructor(
    val talker:String,
    private val allowed:()->Boolean,
    private val current:()->Boolean,
    private val picker:(Boolean)->Unit,
    private val dismissed:()->Unit
) : Dialog.DialogHandle {
    class PrepareException(val stage: String, cause: Throwable) : IllegalStateException("天天动听准备失败：$stage", cause)

    private val closed=AtomicBoolean(false)
    private val closedSignal=CountDownLatch(1)
    val prepareThread=Thread.currentThread()
    var showCalls=0; private set
    var resumeCalls=0; private set
    var frame=-1; private set
    var picking=false; private set
    var failShow=false
    private var shown=false

    fun isClosed()=closed.get()
    fun isAllowed()=!isClosed() && allowed()
    fun sendAllowed()=!isClosed() && current()
    fun show() {
        check(Looper.myLooper()==Looper.getMainLooper())
        check(isAllowed() && !Dialog.handle.isShowing()) { "Loading layer must be removed first" }
        if (failShow) error("fixture show failure")
        showCalls++; frame=View.animationFrames; shown=true
        Dialog.kind="music"; Dialog.handle=this
    }
    fun beginPicker() { check(isAllowed()); picking=true; picker(true) }
    fun resume() {
        check(Looper.myLooper()==Looper.getMainLooper())
        resumeCalls++
        if (picking) { picking=false; picker(false) }
    }
    fun dismiss() { close(); dismissed() }
    override fun isShowing()=!isClosed() && shown
    override fun close() {
        if (closed.compareAndSet(false,true)) {
            shown=false; picking=false; picker(false); closedSignal.countDown()
        }
    }
    fun awaitClosed() { check(closedSignal.await(4,TimeUnit.SECONDS)) { "Session leaked after cancellation" } }

    companion object {
        private val preparing=LinkedBlockingQueue<TiantianMusicModuleSession>()
        val prepareCalls=AtomicInteger()
        val prepareHook=AtomicReference<((TiantianMusicModuleSession)->Unit)?>()
        fun nextPrepared()=checkNotNull(preparing.poll(4,TimeUnit.SECONDS)) { "Missing background prepare" }
        fun prepare(context:Context,activity:Activity,classLoader:ClassLoader,talker:String,
                    isAllowed:()->Boolean,onPickerState:(Boolean)->Unit,onDismiss:()->Unit,
                    isCurrent:()->Boolean=isAllowed):TiantianMusicModuleSession {
            check(Looper.myLooper()!=Looper.getMainLooper()) { "prepare must stay off the UI thread" }
            check(context===activity && classLoader===activity.classLoader && talker=="alice" && isAllowed())
            val session=TiantianMusicModuleSession(talker,isAllowed,isCurrent,onPickerState,onDismiss)
            prepareCalls.incrementAndGet()
            val hook=prepareHook.getAndSet(null)
            preparing.offer(session)
            try { hook?.invoke(session) } catch (failure:Throwable) { session.close(); throw failure }
            // Intentionally allow a late result: runtime must still own/close it.
            return session
        }
    }
}
