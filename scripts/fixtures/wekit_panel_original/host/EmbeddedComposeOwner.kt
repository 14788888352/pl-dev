package t.mma.ui.miuix

import android.view.View
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryOwner

class EmbeddedComposeOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner,
    NavigationEventDispatcherOwner {
    override val lifecycle: Lifecycle get() = TODO("host lifecycle")
    override val savedStateRegistry: SavedStateRegistry get() = TODO("host saved state")
    override val viewModelStore: ViewModelStore get() = TODO("host view models")
    override val navigationEventDispatcher: NavigationEventDispatcher get() = TODO("host navigation")
    fun install(view: View) = Unit
    fun clear(view: View) = Unit
    fun installComposition(view: ComposeView) = Unit
    fun attach() = Unit
    fun destroy() = Unit
    fun setActive(active: Boolean) = Unit
}
