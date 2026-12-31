package t.mma.hooks.items.groupautomute
/** Only the unrelated auto-mute runtime exclusion is a project port. */
object GroupAutoMuteSettings {
    const val PREFS_NAME = "Hchat_group_auto_mute_config"
    fun isRuntimeStateKey(key: String) = false
}
