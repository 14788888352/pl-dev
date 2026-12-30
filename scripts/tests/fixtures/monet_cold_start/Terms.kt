package t.mma.preferences
import android.content.Context
object TermsGate {
    var accepted = true
    fun isAccepted(context: Context) = accepted
}
