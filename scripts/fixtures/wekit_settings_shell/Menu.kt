package t.mma.hooks.items.messagemenuaggregate
object MessageMenuAggregateSettings {
 fun savesImmediately(context: android.content.Context): Boolean = runCatching {
  val i=context.packageManager.getPackageInfo("com.tencent.mm",0)
  i.versionName=="8.0.80" && i.versionCode==3220
 }.getOrDefault(false)
}
