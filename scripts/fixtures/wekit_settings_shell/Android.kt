package android.content
open class Context(var version: String="8.0.80", var code: Int=3220) {
 val packageName="com.tencent.mm"
 var fail=false
 val packageManager=PackageManager(this)
}
class PackageInfo(val versionName:String,val versionCode:Int)
class PackageManager(private val context:Context) {
 fun getPackageInfo(name:String,flags:Int):PackageInfo {
  check(!context.fail); return PackageInfo(context.version,context.code)
 }
}
