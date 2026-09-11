package `fun`.abbas.replay.recorder.fragment

import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import `fun`.abbas.replay.recorder.api.ReplayWindowBinding
import `fun`.abbas.replay.recorder.api.SessionReplay

/**
 * Optional DialogFragment capture bridge. Register with:
 * `supportFragmentManager.registerFragmentLifecycleCallbacks(callbacks, true)`
 * and unregister symmetrically. Uses [Fragment.onFragmentStarted] so [DialogFragment.dialog]
 * / window are available. Does not replace host dismiss listeners.
 */
class ReplayFragmentCallbacks(
    private val attachDialog: (android.app.Dialog, String) -> ReplayWindowBinding? =
        { dialog, name -> SessionReplay.attachDialog(dialog, name) },
) : FragmentManager.FragmentLifecycleCallbacks() {
    private val bindingsByFragment = HashMap<Int, ReplayWindowBinding>()

    override fun onFragmentStarted(fm: FragmentManager, fragment: Fragment) {
        val dialogFragment = fragment as? DialogFragment ?: return
        val dialog = dialogFragment.dialog ?: return
        val key = System.identityHashCode(fragment)
        if (bindingsByFragment.containsKey(key)) return
        val binding = attachDialog(dialog, fragment.javaClass.simpleName) ?: return
        bindingsByFragment[key] = binding
    }

    override fun onFragmentDetached(fm: FragmentManager, fragment: Fragment) {
        if (fragment !is DialogFragment) return
        bindingsByFragment.remove(System.identityHashCode(fragment))?.detach()
    }
}
