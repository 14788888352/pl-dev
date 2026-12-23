"""Structural integration guards; behavior covered by test_emoji_at_choice_queue.py."""
from pathlib import Path
r=Path(__file__).resolve().parents[1]
s=(r/'app/src/main/java/t/mma/hooks/items/emojiat/EmojiAtRuntime.kt').read_text(encoding='utf-8')
assert 'val args = param.args.clone()' in s
assert 'R.readField(foreground, "d2")' not in s
assert 'choices.offer(Choice(t, method, receiver, args, talker, epoch, account))' in s
assert 'val activity = resumed.get() ?: return' in s
assert 'selfWxId() != request.account' in s
assert 'choices.retry(request)' in s
assert 'MentionSelectionDialogs.showEmojiChoices(activity' in s
assert 'activity.window.decorView.postOnAnimation' in s
assert 'MentionSelectionDialogs.showMembers(activity' in s
assert 'if (index == 0) finishChoice(request, emptyList())' in s
assert 'request.choosingMembers = true' in s and 'val next = ++request.presentation' in s
assert 'members.map { it.id }' in s and 'else finishChoice(request, users)' in s
assert 'resume(request, users)' in s
assert 'private fun intercept(t: EmojiAtLocator.Targets, method: Method, talkerIndex: Int)' in s
assert 'taskSends[param.thisObject]' in s
assert 'listOfNotNull(t.scene, t.modern?.scene).distinct()' in s
assert 'registerActivityLifecycleCallbacks(lifecycle)' in s and 'unregisterActivityLifecycleCallbacks(lifecycle)' in s
assert 'if (activity.isFinishing || activity.isDestroyed) return' in s
assert '适配就绪 微信=${hostProfile?.versionName}/${hostProfile?.versionCode}' in s
assert '微信=$version 阶段=$stage 入口=${targets?.send}' in s
print('PASS cloned native args, main queue, resumed host migration, both send choices, exact-once selection and lifecycle cleanup')
