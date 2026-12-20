package android.view

open class View {
    private val posted = ArrayList<Runnable>()
    fun post(runnable: Runnable): Boolean { posted += runnable; return true }
    fun drainPosted() { while (true) (posted.removeFirstOrNull() ?: return).run() }
    fun pendingPosted(): Int = posted.size
    companion object { const val VISIBLE = 0; const val GONE = 8 }
}
