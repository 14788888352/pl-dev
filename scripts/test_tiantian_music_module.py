#!/usr/bin/env python3
"""Run complete embedded-music Kotlin adapters and vendored BeanShell offline.

The two production adapter files are compiled verbatim, rather than extracted or
reimplemented.  The vendored BeanShell parser/interpreter/class generator is real;
only its Android dex loader is replaced with the existing JVM loader fixture.
Android window/storage/host-service boundaries are deterministic JVM fixtures.
The test-only instrumentation agent opens dynamically created jdk.proxy modules
to BeanShell reflection; Android has no Java Platform Module System boundary.
No Gradle, APK, remote music, playback, network, or real message sending is used.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

from test_script_media_subscription import JVM_LOADER, ancestors, find_tools, run
from test_module_script_session import extract_class, extract_generic_function
from test_script_media_subscription import extract_functions


ROOT = Path(__file__).resolve().parents[1]
PRODUCTION = Path("app/src/main/java/t/mma/hooks/items/chatinputmenu")
ASSETS = Path("app/src/main/assets/tiantian_music")


JAVA_FIXTURES = {
    "fixture/JvmOpens.java": r'''package fixture;
import java.lang.instrument.Instrumentation;
import java.util.*;
public final class JvmOpens {
 private static Instrumentation instrumentation;
 public static void premain(String args,Instrumentation value){instrumentation=value;}
 public static void openDynamicProxyModules(){
  if(instrumentation==null)throw new AssertionError("fixture instrumentation agent missing");
  Set<Module> modules=new HashSet<>();
  for(Class<?> type:instrumentation.getAllLoadedClasses())if(type.getModule().isNamed()&&type.getModule().getName().startsWith("jdk.proxy"))modules.add(type.getModule());
  for(Module module:modules){Map<String,Set<Module>> opens=new HashMap<>();for(String pkg:module.getPackages())opens.put(pkg,Set.of(JvmOpens.class.getModule()));
   instrumentation.redefineModule(module,Set.of(),Map.of(),opens,Set.of(),Map.of());}
 }
}
''',
    "android/content/SharedPreferences.java": r'''package android.content;
import java.util.Map;
import java.util.Set;
public interface SharedPreferences {
 Map<String,?> getAll(); String getString(String k,String d); Set<String> getStringSet(String k,Set<String>d);
 int getInt(String k,int d); long getLong(String k,long d); float getFloat(String k,float d); boolean getBoolean(String k,boolean d);
 boolean contains(String k); Editor edit(); void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l);
 void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l);
 interface OnSharedPreferenceChangeListener { void onSharedPreferenceChanged(SharedPreferences p,String k); }
 interface Editor { Editor putString(String k,String v); Editor putStringSet(String k,Set<String>v); Editor putInt(String k,int v);
 Editor putLong(String k,long v); Editor putFloat(String k,float v); Editor putBoolean(String k,boolean v); Editor remove(String k);
 Editor clear(); boolean commit(); void apply(); }
}
''',
    "android/content/Context.java": r'''package android.content;
import java.io.File;
import android.content.res.AssetManager;
import android.content.res.Resources;
public class Context {
 public static final int CONTEXT_IGNORE_SECURITY=2, MODE_PRIVATE=0;
 public static File fixtureRoot, fixtureAssets;
 public static boolean packageLookupDenied;
 public static String returnedPackage="fixture.module";
 public static int packageRequests,hostAssetRequests,moduleAssetRequests;
 private final Resources resources=new Resources();
 public File getFilesDir(){ return new File(fixtureRoot,"files"); }
 public File getCacheDir(){ return new File(fixtureRoot,"cache"); }
 public File getCodeCacheDir(){ return new File(fixtureRoot,"code-cache"); }
 public Context getApplicationContext(){ return this; }
 public ClassLoader getClassLoader(){ return getClass().getClassLoader(); }
 public String getPackageName(){ return "com.tencent.mm"; }
 public Context createPackageContext(String name,int flags)throws android.content.pm.PackageManager.NameNotFoundException{
  packageRequests++;
  if(packageLookupDenied)throw new android.content.pm.PackageManager.NameNotFoundException(name);
  return new Context(){
   @Override public String getPackageName(){return returnedPackage;}
   @Override public AssetManager getAssets(){moduleAssetRequests++;return new AssetManager(fixtureAssets);}
  };
 }
 public Resources getResources(){ return resources; }
 public AssetManager getAssets(){hostAssetRequests++;return new AssetManager(fixtureAssets);}
 public Object getSystemService(String name){ return null; }
 public SharedPreferences getSharedPreferences(String name,int mode){ throw new AssertionError("use fixture storage boundary"); }
}
''',
    "android/content/pm/PackageManager.java": '''package android.content.pm;
public class PackageManager {public static class NameNotFoundException extends Exception {
 public NameNotFoundException(String name){super(name);}
}}
''',
    "android/content/DialogInterface.java": r'''package android.content;
public interface DialogInterface {
 int BUTTON_POSITIVE=-1, BUTTON_NEGATIVE=-2, BUTTON_NEUTRAL=-3;
 void cancel(); void dismiss();
 interface OnClickListener { void onClick(DialogInterface d,int which); }
 interface OnDismissListener { void onDismiss(DialogInterface d); }
 interface OnCancelListener { void onCancel(DialogInterface d); }
 interface OnShowListener { void onShow(DialogInterface d); }
}
''',
    "android/content/res/AssetManager.java": r'''package android.content.res;
import java.io.*;
public class AssetManager {
 private final File root; public AssetManager(File root){ this.root=root; }
 public String[] list(String path){ return new File(root,path).list(); }
 public InputStream open(String path)throws IOException{ return new FileInputStream(new File(root,path)); }
}
''',
    "android/content/res/Resources.java": r'''package android.content.res;
import android.util.DisplayMetrics;
public class Resources {
 private final DisplayMetrics metrics=new DisplayMetrics(); private final Configuration config=new Configuration();
 public DisplayMetrics getDisplayMetrics(){ return metrics; } public Configuration getConfiguration(){ return config; }
}
''',
    "android/content/res/Configuration.java": "package android.content.res; public class Configuration { public int uiMode=16; }\n",
    "android/util/DisplayMetrics.java": "package android.util; public class DisplayMetrics { public float density=1f; public int widthPixels=1080,heightPixels=1920; }\n",
    "android/app/Application.java": r'''package android.app;
import android.content.Context;
import android.os.Bundle;
public class Application extends Context {
 public static int registrations=0, unregistrations=0;
 public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks c){ registrations++; }
 public void unregisterActivityLifecycleCallbacks(ActivityLifecycleCallbacks c){ unregistrations++; }
 public interface ActivityLifecycleCallbacks {
 void onActivityCreated(Activity a,Bundle b); void onActivityStarted(Activity a); void onActivityResumed(Activity a);
 void onActivityPaused(Activity a); void onActivityStopped(Activity a); void onActivitySaveInstanceState(Activity a,Bundle b); void onActivityDestroyed(Activity a);
 }
}
''',
    "android/app/Activity.java": r'''package android.app;
import android.content.Context;
import android.view.Window;
public class Activity extends Context {
 public boolean finishing=false,destroyed=false; private final Application app=new Application(); private final Window window=new Window(this);
 public boolean isFinishing(){ return finishing; } public boolean isDestroyed(){ return destroyed; }
 public Application getApplication(){ return app; } public Window getWindow(){ return window; }
 @Override public Context getApplicationContext(){ return app; }
 public void runOnUiThread(Runnable r){ r.run(); }
}
''',
    "android/app/Dialog.java": r'''package android.app;
import android.content.*;
import android.view.*;
import java.util.*;
public class Dialog implements DialogInterface {
 public static final List<Dialog> instances=new ArrayList<>();
 protected final Context context; private final Window window; public View content;
 public boolean showing=false; public int shows=0,dismisses=0;
 protected DialogInterface.OnDismissListener dismissListener; protected DialogInterface.OnShowListener showListener;
 public Dialog(Context c){ context=c; window=new Window(c); instances.add(this); }
 public void show(){ shows++; showing=true; if(showListener!=null)showListener.onShow(this); }
 public void dismiss(){ dismisses++; boolean was=showing; showing=false; if(was&&dismissListener!=null)dismissListener.onDismiss(this); if(was)window.getDecorView().fixtureDetached(); }
 public void cancel(){ dismiss(); } public boolean isShowing(){ return showing; }
 public Window getWindow(){ return window; } public Context getContext(){ return context; }
 public void setOnDismissListener(DialogInterface.OnDismissListener l){ dismissListener=l; }
 public void setOnShowListener(DialogInterface.OnShowListener l){ showListener=l; }
 public void setOnCancelListener(DialogInterface.OnCancelListener l){}
 public void setCancelable(boolean value){} public void setCanceledOnTouchOutside(boolean value){}
 public void setContentView(View v){ content=v; } public void setTitle(CharSequence title){}
}
''',
    "android/app/AlertDialog.java": r'''package android.app;
import android.content.*;
import android.view.View;
import android.widget.Button;
import java.util.*;
public class AlertDialog extends Dialog {
 public static final int BUTTON_POSITIVE=-1,BUTTON_NEGATIVE=-2,BUTTON_NEUTRAL=-3;
 private final Map<Integer,Button> buttons=new HashMap<>();
 public AlertDialog(Context c){ super(c); }
 public Button getButton(int id){ return buttons.get(id); }
 public static class Builder {
  private final AlertDialog d; public Builder(Context c){d=new AlertDialog(c);}
  public Builder setView(View v){d.content=v;return this;} public Builder setTitle(CharSequence s){return this;}
  public Builder setMessage(CharSequence s){return this;} public Builder setCancelable(boolean v){return this;}
  private Builder button(int id,CharSequence s,DialogInterface.OnClickListener l){Button b=new Button(d.context);b.setText(s);if(l!=null)b.setOnClickListener(v->l.onClick(d,id));d.buttons.put(id,b);return this;}
  public Builder setPositiveButton(CharSequence s,DialogInterface.OnClickListener l){return button(-1,s,l);}
  public Builder setNegativeButton(CharSequence s,DialogInterface.OnClickListener l){return button(-2,s,l);}
  public Builder setNeutralButton(CharSequence s,DialogInterface.OnClickListener l){return button(-3,s,l);}
  public Builder setItems(CharSequence[] s,DialogInterface.OnClickListener l){return this;}
  public Builder setSingleChoiceItems(CharSequence[]s,int n,DialogInterface.OnClickListener l){return this;}
  public AlertDialog create(){return d;} public AlertDialog show(){d.show();return d;}
 }
}
''',
    "android/os/Looper.java": r'''package android.os;
public class Looper {
 private static final Looper MAIN=new Looper(); private static final Thread OWNER=Thread.currentThread();
 public static Looper getMainLooper(){return MAIN;} public static Looper myLooper(){return Thread.currentThread()==OWNER?MAIN:null;}
 public Thread getThread(){return OWNER;}
}
''',
    "android/os/Handler.java": r'''package android.os;
import java.util.*;
public class Handler {
 private static final class Task {final Handler owner;final Runnable runnable;final long due;Task(Handler h,Runnable r,long n){owner=h;runnable=r;due=n;}}
 private static final List<Task> queued=new ArrayList<>();private static long clock=0;
 public Handler(){} public Handler(Looper looper){}
 public boolean post(Runnable r){return postDelayed(r,0);}
 public boolean postDelayed(Runnable r,long delay){synchronized(queued){queued.add(new Task(this,r,clock+Math.max(0,delay)));}return true;}
 public void removeCallbacks(Runnable r){synchronized(queued){queued.removeIf(v->v.owner==this&&v.runnable==r);}}
 public void removeCallbacksAndMessages(Object token){synchronized(queued){queued.removeIf(v->v.owner==this);}}
 public static void advance(long millis){clock+=millis;drain();}
 public static void drain(){int limit=1000;while(limit-->0){Task task=null;synchronized(queued){for(Task candidate:queued){if(candidate.due<=clock){task=candidate;break;}}if(task==null)return;queued.remove(task);}task.runnable.run();}throw new AssertionError("unbounded main queue");}
}
''',
    "android/os/Build.java": "package android.os; public final class Build { public static final class VERSION { public static final int SDK_INT=36; } }\n",
    "android/os/Bundle.java": "package android.os; public class Bundle {}\n",
    "android/view/View.java": r'''package android.view;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import java.util.*;
public class View {
 public static final int VISIBLE=0,INVISIBLE=4,GONE=8;
 public static final List<View> instances=new ArrayList<>();
 protected final Context context; private OnClickListener click; private boolean enabled=true; private Object tag; private ViewGroup.LayoutParams params;
 public View(Context c){context=c;instances.add(this);} public View(Context c,android.util.AttributeSet a){this(c);}
 public Context getContext(){return context;} public Resources getResources(){return context.getResources();}
 public void setOnClickListener(OnClickListener l){click=l;} public boolean performClick(){if(click!=null){click.onClick(this);return true;}return false;}
 public void setOnLongClickListener(OnLongClickListener l){} public void setOnTouchListener(OnTouchListener l){}
 public void setPadding(int a,int b,int c,int d){} public void setBackground(Drawable d){} public void setBackgroundDrawable(Drawable d){}
 public void setBackgroundColor(int c){} public void setElevation(float e){} public void setClipToOutline(boolean b){}
 public void setEnabled(boolean b){enabled=b;} public boolean isEnabled(){return enabled;} public void setVisibility(int v){}
 public void setLayoutParams(ViewGroup.LayoutParams p){params=p;} public ViewGroup.LayoutParams getLayoutParams(){return params;}
 public void setTag(Object t){tag=t;} public Object getTag(){return tag;} public void setMinimumWidth(int x){} public void setMinimumHeight(int x){}
 public void setFocusable(boolean x){} public void setFocusableInTouchMode(boolean x){} public void setAlpha(float x){}
 public void setHorizontalScrollBarEnabled(boolean x){} public void setVerticalScrollBarEnabled(boolean x){}
 public void setId(int id){} public int getWidth(){return 1080;} public int getHeight(){return 1920;}
 public int getMeasuredWidth(){return 100;} public int getMeasuredHeight(){return 40;}
 public int getPaddingLeft(){return 0;} public int getPaddingRight(){return 0;} public int getPaddingTop(){return 0;} public int getPaddingBottom(){return 0;}
 public void measure(int a,int b){} public void layout(int a,int b,int c,int d){} public void invalidate(){} public void requestLayout(){}
 public void setMeasuredDimension(int w,int h){} public void setWillNotDraw(boolean b){}
 public boolean post(Runnable r){return new android.os.Handler().post(r);} public boolean postDelayed(Runnable r,long n){return new android.os.Handler().postDelayed(r,n);}
 public void postOnAnimation(Runnable r){post(r);} public void removeCallbacks(Runnable r){}
 private final List<OnAttachStateChangeListener> attach=new ArrayList<>();
 public void addOnAttachStateChangeListener(OnAttachStateChangeListener l){attach.add(l);}
 public void fixtureDetached(){for(OnAttachStateChangeListener l:new ArrayList<>(attach))l.onViewDetachedFromWindow(this);}
 protected void onDraw(Canvas c){} protected void onMeasure(int w,int h){}
 public interface OnClickListener{void onClick(View v);} public interface OnLongClickListener{boolean onLongClick(View v);}
 public interface OnTouchListener{boolean onTouch(View v,MotionEvent e);}
 public interface OnAttachStateChangeListener{void onViewAttachedToWindow(View v);void onViewDetachedFromWindow(View v);}
 public static class MeasureSpec {public static final int EXACTLY=1073741824,AT_MOST=-2147483648;public static int getSize(int v){return v&0x3fffffff;}public static int getMode(int v){return v&0xc0000000;}public static int makeMeasureSpec(int s,int m){return s|m;}}
}
''',
    "android/view/ViewGroup.java": r'''package android.view;
import android.content.Context;
import java.util.*;
public class ViewGroup extends View {
 public final List<View> children=new ArrayList<>();
 public ViewGroup(Context c){super(c);} public ViewGroup(Context c,android.util.AttributeSet a){super(c,a);}
 public void addView(View v){children.add(v);} public void addView(View v,LayoutParams p){v.setLayoutParams(p);children.add(v);}
 public void addView(View v,int index,LayoutParams p){v.setLayoutParams(p);children.add(index,v);}
 public void removeView(View v){children.remove(v);} public void removeAllViews(){children.clear();}
 public int getChildCount(){return children.size();} public View getChildAt(int i){return children.get(i);}
 public void setClipToPadding(boolean b){} protected void onLayout(boolean c,int l,int t,int r,int b){}
 public static class LayoutParams { public static final int MATCH_PARENT=-1,WRAP_CONTENT=-2;public int width,height;public LayoutParams(int w,int h){width=w;height=h;}}
 public static class MarginLayoutParams extends LayoutParams {public int leftMargin,topMargin,rightMargin,bottomMargin;public MarginLayoutParams(int w,int h){super(w,h);}public void setMargins(int l,int t,int r,int b){leftMargin=l;topMargin=t;rightMargin=r;bottomMargin=b;}}
}
''',
    "android/view/Window.java": r'''package android.view;
import android.content.Context;
import android.graphics.drawable.Drawable;
public class Window {
 private final View decor;public Window(Context c){decor=new View(c);}public View getDecorView(){return decor;}
 public void setBackgroundDrawable(Drawable d){}public void setLayout(int w,int h){}public void setGravity(int g){}
 public void setSoftInputMode(int x){} public void addFlags(int x){} public void clearFlags(int x){}
 public WindowManager.LayoutParams getAttributes(){return new WindowManager.LayoutParams();}public void setAttributes(WindowManager.LayoutParams p){}
}
''',
    "android/widget/TextView.java": r'''package android.widget;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
public class TextView extends View {
 protected CharSequence text="",hint="";
 public TextView(Context c){super(c);}public void setText(CharSequence s){text=s==null?"":s;}public CharSequence getText(){return text;}
 public void setHint(CharSequence s){hint=s;} public CharSequence getHint(){return hint;}
 public void setTextSize(float n){}public void setTextSize(int unit,float n){}public void setTextColor(int c){} public void setHintTextColor(int c){}
 public void setGravity(int g){} public void setTypeface(Typeface t,int style){}public void setTypeface(Typeface t){}
 public void setSingleLine(boolean b){}public void setSingleLine(){}public void setMaxLines(int n){}public int getMaxLines(){return 1;}public void setMinLines(int n){}
 public void setMinWidth(int n){}public void setMinHeight(int n){}public void setAllCaps(boolean b){}public void setInputType(int n){}
 public void setLineSpacing(float x,float y){}public void setSelectAllOnFocus(boolean b){}public void setTextIsSelectable(boolean b){}
 public void setEllipsize(android.text.TextUtils.TruncateAt v){} public void addTextChangedListener(android.text.TextWatcher w){}
 public void setCompoundDrawablePadding(int n){}
}
''',
    "android/widget/Button.java": "package android.widget; public class Button extends TextView { public Button(android.content.Context c){super(c);} }\n",
    "android/widget/EditText.java": "package android.widget; public class EditText extends TextView { public EditText(android.content.Context c){super(c);} public void setSelection(int n){} }\n",
    "android/widget/LinearLayout.java": r'''package android.widget;
import android.content.Context;import android.view.ViewGroup;
public class LinearLayout extends ViewGroup {
 public static final int HORIZONTAL=0,VERTICAL=1;public LinearLayout(Context c){super(c);}public void setOrientation(int x){} public void setGravity(int n){}
 public static class LayoutParams extends ViewGroup.MarginLayoutParams {public float weight; public int gravity;public LayoutParams(int w,int h){super(w,h);}public LayoutParams(int w,int h,float n){super(w,h);weight=n;}}
}
''',
    "android/widget/FrameLayout.java": r'''package android.widget;
public class FrameLayout extends android.view.ViewGroup {
 public FrameLayout(android.content.Context c){super(c);}public static class LayoutParams extends android.view.ViewGroup.MarginLayoutParams {public int gravity;public LayoutParams(int w,int h){super(w,h);}}
}
''',
    "android/widget/ScrollView.java": "package android.widget; public class ScrollView extends FrameLayout { public ScrollView(android.content.Context c){super(c);}public void setFillViewport(boolean b){} public void smoothScrollTo(int x,int y){} }\n",
    "android/widget/HorizontalScrollView.java": "package android.widget; public class HorizontalScrollView extends FrameLayout { public HorizontalScrollView(android.content.Context c){super(c);} }\n",
    "android/widget/SeekBar.java": r'''package android.widget;
public class SeekBar extends android.view.View {
 private int max,progress;public SeekBar(android.content.Context c){super(c);}public void setMax(int n){max=n;}public int getMax(){return max;}
 public void setProgress(int n){progress=n;}public int getProgress(){return progress;}public void setOnSeekBarChangeListener(OnSeekBarChangeListener l){}
 public interface OnSeekBarChangeListener{void onProgressChanged(SeekBar b,int p,boolean u);void onStartTrackingTouch(SeekBar b);void onStopTrackingTouch(SeekBar b);}
}
''',
    "android/widget/CompoundButton.java": r'''package android.widget;
public class CompoundButton extends Button {
 protected boolean checked;private OnCheckedChangeListener listener;public CompoundButton(android.content.Context c){super(c);}
 public void setChecked(boolean v){checked=v;if(listener!=null)listener.onCheckedChanged(this,v);}public boolean isChecked(){return checked;}
 public void setOnCheckedChangeListener(OnCheckedChangeListener l){listener=l;}public void setButtonTintList(android.content.res.ColorStateList l){}public void setButtonDrawable(android.graphics.drawable.Drawable d){}
 public interface OnCheckedChangeListener{void onCheckedChanged(CompoundButton b,boolean value);}
}
''',
    "android/widget/CheckBox.java": "package android.widget; public class CheckBox extends CompoundButton {public CheckBox(android.content.Context c){super(c);}}\n",
    "android/widget/Toast.java": r'''package android.widget;
public class Toast {public static final int LENGTH_SHORT=0,LENGTH_LONG=1;public static int shown=0;
 public static Toast makeText(android.content.Context c,CharSequence s,int n){return new Toast();}public void show(){shown++;}}
''',
    "android/graphics/Color.java": r'''package android.graphics;
public class Color {public static final int WHITE=-1,BLACK=0xff000000,TRANSPARENT=0;
 public static int rgb(int r,int g,int b){return 0xff000000|(r<<16)|(g<<8)|b;}
 public static int argb(int a,int r,int g,int b){return (a<<24)|(r<<16)|(g<<8)|b;}
 public static int parseColor(String s){return s==null?0:(int)Long.parseLong(s.substring(1),16);}
}
''',
    "android/graphics/Typeface.java": "package android.graphics; public class Typeface {public static final Typeface DEFAULT=new Typeface();public static final int NORMAL=0,BOLD=1;public static Typeface create(Typeface t,int s){return t;}}\n",
    "android/graphics/drawable/Drawable.java": "package android.graphics.drawable; public class Drawable {}\n",
    "android/graphics/drawable/GradientDrawable.java": r'''package android.graphics.drawable;
public class GradientDrawable extends Drawable {public static final int RECTANGLE=0,OVAL=1;
 public GradientDrawable(){}public void setColor(int c){}public void setCornerRadius(float n){}public void setCornerRadii(float[] n){}
 public void setStroke(int n,int c){}public void setShape(int n){}public void setSize(int w,int h){} }
''',
    "android/graphics/drawable/StateListDrawable.java": "package android.graphics.drawable;public class StateListDrawable extends Drawable{public void addState(int[] states,Drawable d){}}\n",
    "android/graphics/drawable/InsetDrawable.java": "package android.graphics.drawable;public class InsetDrawable extends Drawable{public InsetDrawable(Drawable d,int l,int t,int r,int b){}}\n",
    "android/graphics/Paint.java": r'''package android.graphics;
public class Paint {public static final int ANTI_ALIAS_FLAG=1;public Paint(){}public Paint(int n){}
 public void setColor(int n){}public void setTextSize(float n){}public void setStyle(Style s){}public void setStrokeWidth(float n){}
 public void setTypeface(Typeface f){}public void setAntiAlias(boolean b){}public void setTextAlign(Align a){}
 public float measureText(String s){return s.length()*10;}public float ascent(){return -10;}public float descent(){return 3;}
 public enum Style{FILL,STROKE}public enum Align{LEFT,CENTER,RIGHT}}
''',
    "android/text/TextUtils.java": "package android.text; public class TextUtils {public enum TruncateAt{END}public static boolean isEmpty(CharSequence s){return s==null||s.length()==0;}}\n",
    "okhttp3/OkHttpClient.java": r'''package okhttp3;
public class OkHttpClient {
 private final Dispatcher dispatcher=new Dispatcher();private final ConnectionPool pool=new ConnectionPool();
 public Dispatcher dispatcher(){return dispatcher;}public Dispatcher getDispatcher(){return dispatcher;}
 public ConnectionPool connectionPool(){return pool;}public ConnectionPool getConnectionPool(){return pool;}
 public static class Dispatcher {public int cancelled=0;private final java.util.concurrent.ExecutorService executor=java.util.concurrent.Executors.newSingleThreadExecutor();
 public void cancelAll(){cancelled++;}public java.util.concurrent.ExecutorService executorService(){return executor;}public java.util.concurrent.ExecutorService getExecutorService(){return executor;}}
 public static class ConnectionPool {public int evicted=0;public void evictAll(){evicted++;}}
 public static class Builder {public Builder connectTimeout(java.time.Duration d){return this;}public Builder callTimeout(java.time.Duration d){return this;}public Builder readTimeout(java.time.Duration d){return this;}public OkHttpClient build(){return new OkHttpClient();}}
}
''',
    "com/alibaba/fastjson2/JSONObject.java": r'''package com.alibaba.fastjson2;
public class JSONObject extends java.util.LinkedHashMap<String,Object> {
 public String getString(String k){Object v=get(k);return v==null?null:String.valueOf(v);}
 public JSONObject getJSONObject(String k){return (JSONObject)get(k);}public JSONArray getJSONArray(String k){return (JSONArray)get(k);}
 public int getIntValue(String k){Object v=get(k);return v instanceof Number?((Number)v).intValue():0;}
 public long getLongValue(String k){Object v=get(k);return v instanceof Number?((Number)v).longValue():0;}
 public boolean getBooleanValue(String k){return Boolean.TRUE.equals(get(k));}public String toJSONString(){return "{}";}
}
''',
    "com/alibaba/fastjson2/JSONArray.java": r'''package com.alibaba.fastjson2;
public class JSONArray extends java.util.ArrayList<Object> {
 public String getString(int i){return String.valueOf(get(i));}public JSONObject getJSONObject(int i){return (JSONObject)get(i);}
 public JSONArray getJSONArray(int i){return (JSONArray)get(i);}public String toJSONString(){return "[]";}
}
''',
    "com/alibaba/fastjson2/JSON.java": r'''package com.alibaba.fastjson2;
public class JSON {
 public static JSONObject parseObject(String s){if(s.equals("{}"))return new JSONObject();throw new AssertionError("JSON parsing outside UI fixture");}
 public static JSONArray parseArray(String s){if(s.equals("[]"))return new JSONArray();throw new AssertionError("JSON parsing outside UI fixture");}
 public static String toJSONString(Object o){return String.valueOf(o);}
}
''',
    "com/tencent/mm/opensdk/modelmsg/WXMediaMessage.java": "package com.tencent.mm.opensdk.modelmsg;public class WXMediaMessage {public interface IMediaObject{}}\n",
    "com/tencent/mm/opensdk/modelmsg/WXMusicObject.java": "package com.tencent.mm.opensdk.modelmsg;public class WXMusicObject implements WXMediaMessage.IMediaObject{}\n",
    "com/tencent/wcdb/database/SQLiteDatabase.java": "package com.tencent.wcdb.database;public class SQLiteDatabase{}\n",
    "okhttp3/MediaType.java": "package okhttp3;public class MediaType{}\n",
    "okhttp3/Request.java": "package okhttp3;public class Request{public static class Builder{}}\n",
    "okhttp3/RequestBody.java": "package okhttp3;public class RequestBody{}\n",
    "okhttp3/Response.java": "package okhttp3;public class Response{}\n",
    "de/robv/android/xposed/XC_MethodHook.java": r'''package de.robv.android.xposed;
public class XC_MethodHook {public static class MethodHookParam {public Object thisObject;public Object[] args;public Object getResult(){return null;}public void setResult(Object o){}}
 protected void beforeHookedMethod(MethodHookParam p)throws Throwable{} protected void afterHookedMethod(MethodHookParam p)throws Throwable{}
 public class Unhook {public void unhook(){}}}
''',
    "de/robv/android/xposed/XposedBridge.java": "package de.robv.android.xposed;public class XposedBridge {}\n",
    "me/hd/wauxv/plugin/api/callback/PluginCallBack.java": r'''package me.hd.wauxv.plugin.api.callback;
public class PluginCallBack {public interface HttpCallback {void onSuccess(int status,String value);void onError(Exception error);}public interface DownloadCallback {void onSuccess(java.io.File file);void onError(Exception error);}}
''',
}


KOTLIN_FIXTURES = {
    "Storage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage {
    val stores = mutableMapOf<String, MemoryPreferences>()
    fun preferences(context: Context, name: String): SharedPreferences = stores.getOrPut(name) { MemoryPreferences() }
    fun resourceDirectory(context: Context, name: String): java.io.File = java.io.File(context.filesDir, "resources/$name").apply { mkdirs() }
}
class MemoryPreferences : SharedPreferences {
    val values = linkedMapOf<String, Any?>()
    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(k: String, d: String?): String? = if (values.containsKey(k)) values[k] as? String else d
    @Suppress("UNCHECKED_CAST") override fun getStringSet(k: String, d: MutableSet<String>?): MutableSet<String>? = (values[k] as? Set<String>)?.toMutableSet() ?: d
    override fun getInt(k: String, d: Int) = (values[k] as? Number)?.toInt() ?: d
    override fun getLong(k: String, d: Long) = (values[k] as? Number)?.toLong() ?: d
    override fun getFloat(k: String, d: Float) = (values[k] as? Number)?.toFloat() ?: d
    override fun getBoolean(k: String, d: Boolean) = values[k] as? Boolean ?: d
    override fun contains(k: String) = values.containsKey(k)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        override fun putString(k: String, v: String?) = apply { if(v == null) values.remove(k) else values[k] = v }
        override fun putStringSet(k: String, v: MutableSet<String>?) = apply { values[k] = v?.toSet() }
        override fun putInt(k: String, v: Int) = apply { values[k] = v }
        override fun putLong(k: String, v: Long) = apply { values[k] = v }
        override fun putFloat(k: String, v: Float) = apply { values[k] = v }
        override fun putBoolean(k: String, v: Boolean) = apply { values[k] = v }
        override fun remove(k: String) = apply { values.remove(k) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() {}
    }
}
''',
    "Misc.kt": '''package t.mma
object BuildConfig { const val APPLICATION_ID = "fixture.module" }
''',
    "Log.kt": '''package t.mma.utils
object HLog { val errors = mutableListOf<String>(); fun e(message:String,error:Throwable?) { errors += "$message: $error" } }
''',
    "DialogHost.kt": '''package t.mma.ui.miuix
import android.app.Activity
object VoiceForwardMiuixDialog {
    interface DialogHandle { fun close(); fun isShowing(): Boolean }
    enum class DialogPosition { CENTER; companion object { fun from(value: String?) = CENTER } }
    class Choice(val selected:(Int)->Unit, val dismissed:()->Unit): DialogHandle {
        var showing = true; var closeCount = 0
        override fun close() { closeCount++; if(showing) { showing = false; dismissed() } }
        override fun isShowing() = showing
    }
    val choices = mutableListOf<Choice>()
    fun showChoices(activity: Activity, title:String, summary:String, choices:List<Pair<String,String>>,
                    onSelected:(Int)->Unit, onDismiss:()->Unit, position:DialogPosition):DialogHandle =
        Choice(onSelected,onDismiss).also { this.choices += it }
}
''',
    "Api.kt": '''package t.mma.hooks.api.core
import java.io.File
object WeChatApis {
    val voices = Voices(); val files = Files()
    fun media(): Media? = Media()
    fun message(): Message? = Message()
    class Message { fun sender(): Sender? = Sender() }
    val xmlGates = mutableListOf<()->Boolean>()
    class Sender { fun sendCardXml(talker:String,xml:String,guard:()->Boolean):Boolean { xmlGates += guard; return guard() } }
    class Media { fun voices(): Voices? = WeChatApis.voices; fun files(): Files? = WeChatApis.files }
    class Voices {
        data class Sent(val talker:String,val path:File,val type:String,val actual:Int,val shown:Int,val allowed:()->Boolean)
        val calls = mutableListOf<Sent>()
        fun sendPickedVoice(talker:String,path:File,type:String,actual:Int,shown:Int,allowed:()->Boolean):Boolean {
            calls += Sent(talker,path,type,actual,shown,allowed); return true
        }
    }
    class Files {
        val gates = mutableListOf<()->Boolean>()
        fun shareMusic(talker:String,title:String,artist:String,url:String,audio:String,thumb:ByteArray?,appId:String,allowed:()->Boolean):Boolean {
            gates += allowed; return true
        }
    }
}
''',
    "Runtime.kt": '''package t.mma.hooks.items.script
import android.content.Context
import bsh.Interpreter
import bsh.Primitive
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantLock
import t.mma.utils.HLog
class ScriptPluginBridge { var releases=0;fun unhookPlugin(id:String){releases++} }
class ScriptWaBridge { var releases=0; fun dispose(){releases++} }
internal object ScriptPluginRuntime {
    private const val TAG = "module-fixture"
    private val interpreterLocks = WeakHashMap<Interpreter, ReentrantLock>()
    val sessions = mutableListOf<ModuleScriptSession>()
    val interpreters = mutableListOf<Interpreter>()
    var beforeOpen: (() -> Unit)? = null
    var afterOpen: (() -> Unit)? = null
    fun openModuleSession(context:Context,classLoader:ClassLoader,pluginDir:File,cacheDir:File):ModuleScriptSession {
        beforeOpen?.invoke()
        val shell = Interpreter(); shell.setClassLoader(classLoader)
        shell.set("pluginDir", pluginDir.absolutePath); shell.set("pluginDirFile",pluginDir)
        shell.set("cacheDir",cacheDir.absolutePath); shell.set("cacheDirFile",cacheDir)
        shell.set("hostContext",context); shell.set("context",context); shell.set("classLoader",classLoader)
        shell.set("pluginVersion","fixture");shell.set("pluginName","fixture");shell.set("pluginId","fixture")
        shell.eval("import android.app.*; import android.content.*; import java.util.*; import java.util.function.Consumer; void log(Object s) {} void toast(String s) {}")
        return ModuleScriptSession(shell, ScriptPluginBridge(),ScriptWaBridge(),"module-fixture").also {
            sessions += it; interpreters += shell; afterOpen?.invoke()
        }
    }
/* PRODUCTION_SESSION */
}
''',
    "TiantianMusicModuleFixture.kt": r'''package t.mma.hooks.items.chatinputmenu
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import bsh.Interpreter
import bsh.Parser
import java.io.File
import java.io.StringReader
import java.util.function.Consumer
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.script.ScriptPluginRuntime
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.utils.HLog

private fun parse(source:String) {
    val parser = Parser(StringReader(source)); var count = 0
    while(!parser.Line()) count++
    check(count > 100)
}

fun main(args:Array<String>) {
    val assets = File(args[0]); val root = File(args[1]).apply { mkdirs() }
    Context.fixtureRoot = root; Context.fixtureAssets = assets.parentFile
    Looper.getMainLooper() // Establish the deterministic fixture UI thread.
    val deniedNetwork = java.util.concurrent.atomic.AtomicInteger()
    java.net.URL.setURLStreamHandlerFactory { protocol ->
        if(protocol == "http" || protocol == "https") object: java.net.URLStreamHandler() {
            override fun openConnection(url:java.net.URL):java.net.URLConnection {
                deniedNetwork.incrementAndGet(); error("network outside offline fixture: $url")
            }
        } else null
    }
    val payload = File(assets,"sound_payload.java").readText()
    val compat = File(assets,"sound_tools_compat.java").readText()
    val patcher = Interpreter(); patcher.eval(compat); patcher.set("__source",payload)
    val patched = patcher.eval("GM_S_basePatch(__source);") as String
    val prepared = TiantianMusicSourceAdapter.prepare(patched)
    check(prepared.length > 500_000) { "full payload unexpectedly pruned: ${prepared.length}" }
    parse(prepared)
    val sample = "@Override X x; String s=\"@Override\"; char c='@'; // @Override\n/* @Override */\n@OverrideMore y;"
    val stripped = TiantianMusicSourceAdapter.withoutOverrideAnnotations(sample)
    check(stripped == "         " + sample.substring(9)) { "annotation filter changed literal/comment/identifier bytes" }
    listOf("GM_S_MAIN_UI_V7", "GM_S_INDEPENDENT_PAGES_V5", "GM_S_bindMainControls(previewClip, stop, GL_START_INPUT, GL_END_INPUT);",
        "卡片标题", "智能找副歌", "发送卡片", "__hchat_module_session.primaryDismissed").forEach { check(prepared.contains(it)) {it} }
    println("PASS unchanged production source adapter + real BeanShell compat patch/parser; full payload ${prepared.length} chars")

    val activity = Activity(); var allowed = true; var current = true; var dismissed = 0; val picker = mutableListOf<Boolean>()
    Context.packageLookupDenied = true
    val session = TiantianMusicModuleSession.prepare(activity, activity, activity.classLoader,
        "fixture@chatroom", { allowed }, { picker += it }, { dismissed++ }, { current })
    check(Context.packageRequests == 0 && Context.hostAssetRequests == 0 && Context.moduleAssetRequests == 0) {
        "module-owned classloader resources unexpectedly required a package context or host assets"
    }
    val script = ScriptPluginRuntime.sessions.last()
    val raw = ScriptPluginRuntime.interpreters.last()
    check(!session.isShowing())
    check(session.activity() === activity && session.talker() == "fixture@chatroom")
    check(script.invoke("getTargetTalker") == "fixture@chatroom")
    check(script.invoke("getTopActivity") === activity)
    session.putString("string","quotes\"\n雪"); check(script.invoke("getString","string","fallback") == "quotes\"\n雪")
    script.invoke("putInt","int",42); check(session.getInt("int",0) == 42)
    script.invoke("putBoolean","bool",true); check(session.getBoolean("bool",false))
    session.putString("bool-text","off"); check(!session.getBoolean("bool-text",true))
    session.putLong("long",12345678901L); check(script.invoke("getLong","long",0L) == 12345678901L)
    session.putFloat("float",1.25f); check(session.getFloat("float",0f) == 1.25f)
    session.putStringSet("set",setOf("a","雪")); check(session.getStringSet("set",null) == setOf("a","雪"))
    check(session.getString("missing","fallback") == "fallback")
    check(session.getInt("string",7) == 7)
    println("PASS complete patched payload eval; module-owned current talker/activity and configuration bridge")

    session.show()
    check(session.isShowing())
    check((raw.get("GL_DIALOG") as Dialog).isShowing)
    check(View.instances.filterIsInstance<TextView>().map {it.text.toString()}.containsAll(listOf("音乐工厂","动态增强","Hi-Fi 原音","智能找副歌","发送语音","发送卡片","伪装卡片")))
    script.invoke("_0x892b") // Original voice settings; no media resolution or playback.
    check(Dialog.instances.count {it.isShowing} >= 2)
    (raw.get("GL_DIALOG") as Dialog).dismiss(); Handler.drain(); Handler.advance(300)
    check(session.isAlive() && session.isShowing() && dismissed == 0) {"main dismiss closed the still-open original child dialog"}
    val detached = Dialog(activity); check(session.track(detached)); check(detached.shows == 0)
    detached.show()
    var selected = -1
    check(session.showChoices("songs","offline fixture",listOf("a","b"),null,Consumer {selected=it}))
    val choice = VoiceForwardMiuixDialog.choices.last(); choice.selected(1); check(selected == 1)
    session.pickerState(true); check(picker.last()); session.resume(); check(!picker.last())
    val voice = File(root,"fixture.silk").apply { writeText("fixture-not-played") }
    check(session.sendVoice("fixture@chatroom",voice.absolutePath,12,99))
    check(WeChatApis.voices.calls.last().actual == 12000 && WeChatApis.voices.calls.last().shown == 60000)
    check(!session.sendVoice("wrong@chatroom",voice.absolutePath,12,3))
    check(session.shareMusic("fixture@chatroom","title","artist","https://example.invalid/page","https://example.invalid/audio",null,""))
    check(session.sendXml("fixture@chatroom","<fixture/>"))
    val voiceGate=WeChatApis.voices.calls.last().allowed; val cardGate=WeChatApis.files.gates.last()
    val xmlGate = WeChatApis.xmlGates.last()
    check(voiceGate() && cardGate() && xmlGate())
    current=false; check(!voiceGate() && !cardGate() && !xmlGate())
    allowed=false; check(session.activity() == null); choice.selected(0); check(selected == 1)
    allowed=true; current=true
    fixture.JvmOpens.openDynamicProxyModules() // Android has no JDK dynamic-proxy module barrier.
    session.close(); session.close(); Handler.drain()
    check(!session.isShowing() && !session.isAlive())
    check(Dialog.instances.none {it.isShowing})
    check(choice.closeCount == 1 && !voiceGate() && !cardGate())
    val late=Dialog(activity); check(!session.track(late)); check(late.shows == 0 && late.dismisses == 1)
    check(!session.showChoices("late",null,listOf("a"),null,Consumer {selected=it}))
    session.putInt("int",88); check(session.getInt("int",0) == 42)
    check(runCatching {script.eval("1;")}.isFailure)
    check((raw.get("GL_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown) {"GL_EXECUTOR leaked; errors="+HLog.errors.joinToString("\n")}
    check((raw.get("GL_SEARCH_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown) {"GL_SEARCH_EXECUTOR leaked; errors="+HLog.errors.joinToString("\n")}
    val http = raw.get("_0z3e49") as okhttp3.OkHttpClient
    check(http.dispatcher().cancelled == 1 && http.connectionPool().evicted == 1 && http.dispatcher().executorService().isShutdown)
    check(deniedNetwork.get() == 0) {"payload attempted ${deniedNetwork.get()} network connections"}
    check(dismissed == 0) {"explicit close unexpectedly reentered owner dismiss"}
    check(HLog.errors.isEmpty()) {HLog.errors.joinToString("\n")}
    fun settleCase(background: Boolean) {
        var closed = 0; val states = mutableListOf<Boolean>()
        val owner = TiantianMusicModuleSession.prepare(activity,activity,activity.classLoader,"fixture@chatroom",{true},{states+=it},{closed++})
        val shell = ScriptPluginRuntime.interpreters.last()
        owner.show()
        if(background) owner.beginBackground() else owner.pickerState(true)
        (shell.get("GL_DIALOG") as Dialog).dismiss()
        Handler.drain(); Handler.advance(300)
        check(owner.isAlive() && owner.isShowing() && closed == 0) {"active ${if(background) "chorus" else "SAF picker"} owner closed early"}
        if(background) owner.backgroundFinished() else owner.resume() // Cancelled picker also resumes without a result.
        fixture.JvmOpens.openDynamicProxyModules()
        Handler.advance(300); Handler.drain()
        check(!owner.isAlive() && !owner.isShowing() && closed == 1)
        Handler.advance(300); owner.close(); check(closed == 1)
        check((shell.get("GL_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown)
        check((shell.get("GL_SEARCH_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown)
        if(!background) check(states.contains(true) && !states.last())
        check(HLog.errors.isEmpty()) {HLog.errors.joinToString("\n")}
    }
    settleCase(true); settleCase(false)
    var cancelCalls = 0
    val countBeforeCancel = ScriptPluginRuntime.sessions.size
    val cancelled = runCatching { TiantianMusicModuleSession.prepare(activity,activity,activity.classLoader,
        "fixture@chatroom", { ++cancelCalls == 1 }, {}, {}) }.exceptionOrNull() as TiantianMusicModuleSession.PrepareException
    check(cancelled.stage == "检查聊天状态" && cancelled.cause is IllegalStateException)
    check(ScriptPluginRuntime.sessions.size == countBeforeCancel)
    ScriptPluginRuntime.afterOpen = { allowed = false }
    val failedCleanup = IllegalArgumentException("fixture cleanup failure")
    val latePrepare = runCatching { TiantianMusicModuleSession.prepare(activity,activity,activity.classLoader,
        "fixture@chatroom", { allowed }, { throw failedCleanup }, {}) }.exceptionOrNull() as TiantianMusicModuleSession.PrepareException
    ScriptPluginRuntime.afterOpen = null
    fixture.JvmOpens.openDynamicProxyModules(); Handler.drain()
    check(latePrepare.stage == "检查聊天状态" && latePrepare.cause is IllegalStateException)
    check(latePrepare.suppressed.any { it === failedCleanup }) { "cleanup replaced or hid preparation failure" }
    check(runCatching { ScriptPluginRuntime.sessions.last().eval("1;") }.isFailure)
    val lateShell = ScriptPluginRuntime.interpreters.last()
    check((lateShell.get("GL_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown)
    check((lateShell.get("GL_SEARCH_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown)
    allowed = true
    val openFailure = IllegalStateException("fixture create failure")
    ScriptPluginRuntime.beforeOpen = { throw openFailure }
    val creating = runCatching { TiantianMusicModuleSession.prepare(activity,activity,activity.classLoader,
        "fixture@chatroom", { true }, {}, {}) }.exceptionOrNull() as TiantianMusicModuleSession.PrepareException
    ScriptPluginRuntime.beforeOpen = null
    check(creating.stage == "创建脚本会话" && creating.cause === openFailure)
    println("PASS module classloader resources with denied package visibility; no host/package assets touched")
    println("PASS staged create/cancel/late errors retain original cause and suppressed cleanup; late shell and executors released")
    println("PASS original main panel and voice-settings subdialog built using full payload; track never auto-shows")
    println("PASS choices/config/send gates, picker cancellation, idempotent close, executor/HTTP shutdown, and late-result rejection")
    println("PASS main dismiss retains child window; background chorus and SAF picker defer settle until completion/cancellation")
    println("PASS zero network attempts; no real playback/codec/message sending; Android/JNI/R8/device boundaries remain fixtures")
}
''',
    "TiantianMusicPrepareFallbackFixture.kt": r'''package t.mma.hooks.items.chatinputmenu
import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import bsh.TargetError
import java.io.File
import t.mma.hooks.items.script.ScriptPluginRuntime
import t.mma.utils.HLog

fun main(args:Array<String>) {
    val assets = File(args[0]); val root = File(args[1]).apply { mkdirs() }
    Context.fixtureRoot = root; Context.fixtureAssets = assets.parentFile
    Context.packageLookupDenied = false
    Looper.getMainLooper()
    check(checkNotNull(TiantianMusicModuleSession::class.java.classLoader).getResourceAsStream(
        "assets/tiantian_music/sound-clip-helper.dex") == null) { "fallback fixture leaked complete module loader assets" }
    val networkAttempts = java.util.concurrent.atomic.AtomicInteger()
    java.net.URL.setURLStreamHandlerFactory { protocol ->
        if(protocol == "http" || protocol == "https") object: java.net.URLStreamHandler() {
            override fun openConnection(url:java.net.URL):java.net.URLConnection {
                networkAttempts.incrementAndGet(); error("network outside offline fallback fixture: $url")
            }
        } else null
    }
    val activity = Activity()
    fun prepare() = TiantianMusicModuleSession.prepare(activity,activity,activity.classLoader,
        "fixture@chatroom", { true }, {}, {})
    fun failed(stage:String):TiantianMusicModuleSession.PrepareException {
        val caught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker = Thread { caught.set(runCatching { prepare() }.exceptionOrNull()) }
        worker.start(); worker.join()
        // Production posts failure cleanup to Android main. Open JVM-only proxy
        // modules before draining the same queue; Android has no JPMS boundary.
        fixture.JvmOpens.openDynamicProxyModules(); Handler.drain()
        val error = caught.get()
        check(error is TiantianMusicModuleSession.PrepareException && error.stage == stage) { "expected $stage, got $error" }
        check(error.cause != null)
        return error
    }
    val session = prepare()
    check(Context.packageRequests == 1 && Context.moduleAssetRequests == 3 && Context.hostAssetRequests == 0)
    fixture.JvmOpens.openDynamicProxyModules(); session.close(); Handler.drain()
    check(runCatching {ScriptPluginRuntime.sessions.last().eval("1;")}.isFailure)
    check(HLog.errors.isEmpty()) {HLog.errors.joinToString("\n")}
    val moduleReads = Context.moduleAssetRequests
    Context.returnedPackage = "com.tencent.mm"
    val rejected = failed("读取内置资源")
    check(rejected.cause is IllegalStateException && Context.moduleAssetRequests == moduleReads && Context.hostAssetRequests == 0)
    Context.returnedPackage = "fixture.module" // Failed contexts are never cached.
    val stagedRoot = File(root,"broken-assets").apply { mkdirs() }
    Context.fixtureAssets = stagedRoot
    val missing = failed("读取内置资源")
    check(missing.cause is java.io.FileNotFoundException && missing.cause!!.suppressed.isNotEmpty())
    val packaged = File(stagedRoot,"tiantian_music").apply { mkdirs() }
    assets.listFiles()!!.filter {it.isFile}.forEach {it.copyTo(File(packaged,it.name),overwrite=true)}
    val compat = File(packaged,"sound_tools_compat.java")
    compat.writeText("void broken( {")
    val corrupt = failed("加载兼容补丁")
    check(corrupt.cause is bsh.EvalError)
    check(corrupt.suppressed.isNotEmpty()) { "missing cleanup callbacks must remain secondary errors" }
    check(runCatching {ScriptPluginRuntime.sessions.last().eval("1;")}.isFailure)
    compat.writeText("String GM_S_basePatch(String input) { throw new IllegalStateException(\"fixture patch\"); }")
    val patch = failed("生成兼容源码")
    check(patch.cause is TargetError && (patch.cause as TargetError).target is IllegalStateException)
    check(runCatching {ScriptPluginRuntime.sessions.last().eval("1;")}.isFailure)
    File(assets,"sound_tools_compat.java").copyTo(compat,overwrite=true)
    File(packaged,"sound_payload.java").appendText("\nthrow new IllegalStateException(\"fixture init\");\n")
    val initialize = failed("初始化原插件")
    check(initialize.cause is TargetError && (initialize.cause as TargetError).target is IllegalStateException)
    fixture.JvmOpens.openDynamicProxyModules(); Handler.drain()
    val raw = ScriptPluginRuntime.interpreters.last()
    check((raw.get("GL_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown) {
        "partial GL_EXECUTOR cleanup failed: " + initialize.suppressed.joinToString("\n") {it.stackTraceToString()}
    }
    check((raw.get("GL_SEARCH_EXECUTOR") as java.util.concurrent.ExecutorService).isShutdown) {
        "partial GL_SEARCH_EXECUTOR cleanup failed: " + initialize.suppressed.joinToString("\n") {it.stackTraceToString()}
    }
    check(runCatching {ScriptPluginRuntime.sessions.last().eval("1;")}.isFailure)
    check(Context.hostAssetRequests == 0)
    check(networkAttempts.get() == 0)
    check(HLog.errors.isEmpty()) {HLog.errors.joinToString("\n")}
    println("PASS verified module-context fallback, wrong-package rejection, no host AssetManager, retry without failed-context cache")
    println("PASS missing asset/corrupt compat/patch TargetError/initialization TargetError stage+cause and partial-session cleanup")
}
''',
}


SOURCE_MAIN = r'''package t.mma.hooks.items.chatinputmenu
import bsh.Interpreter
import bsh.Parser
import java.io.File
import java.io.StringReader
fun main(args:Array<String>) {
    val assets=File(args[0]);val payload=File(assets,"sound_payload.java").readText()
    val interpreter=Interpreter();interpreter.eval(File(assets,"sound_tools_compat.java").readText())
    interpreter.set("payload",payload)
    val patched=interpreter.eval("GM_S_basePatch(payload);") as String
    val prepared=TiantianMusicSourceAdapter.prepare(patched)
    val parser=Parser(StringReader(prepared));var count=0;while(!parser.Line())count++
    check(count>100 && prepared.length>500000)
    check(prepared.contains("__hchat_module_session.primaryDismissed(dialog);"))
    check(prepared.contains("return __hchat_module_session.getString(key, def);"))
    check(prepared.contains("if (__hchat_module_session.track(dialog)) dialog.show();"))
    check(prepared.contains("__hchat_module_session.dialogBuilder(activity)"))
    check(prepared.contains("__hchat_module_session.resourceDirectory(child)"))
    val sample="@Override X x; String s=\"@Override\"; char c='@'; // @Override\n/* @Override */\n@OverrideMore y;"
    check(TiantianMusicSourceAdapter.withoutOverrideAnnotations(sample)=="         "+sample.substring(9))
    val escaped="String s=\"\\\"@Override\"; char c='\\''; @Override void x() {} // @Override\r\n"
    check(TiantianMusicSourceAdapter.withoutOverrideAnnotations(escaped)==escaped.replace("@Override void","          void"))
    val method="// void sample() { decoy }\nvoid sample() { String brace=\"} \\\" {\"; /* } */ if(true) { char x='}'; } }\nvoid other() {}"
    val replacement=TiantianMusicSourceAdapter.replaceMethod(method,"void sample()","void sample() { return; }")
    check(replacement=="// void sample() { decoy }\nvoid sample() { return; }\nvoid other() {}")
    check(runCatching {TiantianMusicSourceAdapter.replaceMethod(method+"\nvoid sample() {}","void sample()","")}.isFailure)
    check(runCatching {TiantianMusicSourceAdapter.replaceMethod("void sample() {","void sample()","")}.isFailure)
    check(runCatching {TiantianMusicSourceAdapter.prepare(payload)}.isFailure)
    println("PASS unchanged production SourceAdapter: real BeanShell GM_S_basePatch -> prepare -> full payload parse ($count nodes, ${prepared.length} chars)")
    println("PASS codeMask/replaceMethod/dialog gates/config remap and lexical @Override preservation; no payload execution/network")
}
'''


def sdk_jar(args: argparse.Namespace) -> Path:
    if args.android_jar:
        found = args.android_jar
    elif os.environ.get("ANDROID_JAR"):
        found = Path(os.environ["ANDROID_JAR"])
    else:
        locations = [*(p / ".toolchain/android-sdk/platforms/android-36/android.jar"
                       for p in ancestors(ROOT, args.source_root, Path.cwd()))]
        for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            if os.environ.get(key):
                locations.extend(sorted((Path(os.environ[key]) / "platforms").glob("*/android.jar"), reverse=True))
        found = next((p for p in locations if p.is_file()), Path("missing-android.jar"))
    if not found.is_file():
        raise ValueError("Supply --android-jar pointing to a local Android SDK jar (declarations only)")
    return found.resolve()


def compile_beanshell(args: argparse.Namespace, tmp: Path, javac: Path) -> Path:
    if args.bsh_jar:
        if not args.bsh_jar.is_file():
            raise ValueError(f"Missing supplied BeanShell jar: {args.bsh_jar}")
        return args.bsh_jar.resolve()
    classes = tmp / "bsh-classes"
    classes.mkdir()
    source_root = args.source_root / "app/src/main/java/bsh"
    sources = sorted(p for p in source_root.rglob("*.java") if p.name != "BshConvertHelper.java")
    if not sources:
        raise ValueError(f"Missing production BeanShell sources: {source_root}")
    adapter = tmp / "BshConvertHelper.java"
    adapter.write_text(JVM_LOADER, encoding="utf-8")
    argfile = tmp / "bsh-sources.args"
    argfile.write_text("\n".join('"' + p.as_posix() + '"' for p in [*sources, adapter]), encoding="utf-8")
    run([javac, "-encoding", "UTF-8", "-nowarn", "-d", classes, f"@{argfile}"], "compile vendored production BeanShell")
    resources = args.source_root / "app/src/main/resources"
    if resources.is_dir():
        shutil.copytree(resources, classes, dirs_exist_ok=True)
    return classes


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--kotlin-lib", type=Path)
    parser.add_argument("--android-jar", type=Path)
    parser.add_argument("--bsh-jar", type=Path)
    parser.add_argument("--temp-root", type=Path)
    parser.add_argument("--source-only", action="store_true", help="Run the complete pure source preparation/parser smoke test only")
    args = parser.parse_args()
    args.source_root = args.source_root.resolve()
    java, javac, jars = find_tools(args)
    sdk = None if args.source_only else sdk_jar(args)
    production = [args.source_root / PRODUCTION / name for name in
                  ("TiantianMusicModuleSession.kt", "TiantianMusicSourceAdapter.kt")]
    for path in production:
        if not path.is_file():
            raise ValueError(f"Missing production adapter: {path}")
    if args.temp_root:
        args.temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="hchat-tiantian-module-", dir=args.temp_root) as directory:
        tmp = Path(directory)
        bsh = compile_beanshell(args, tmp, javac)
        java_sources = []
        for name, body in ({} if args.source_only else JAVA_FIXTURES).items():
            target = tmp / "java" / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(body, encoding="utf-8")
            java_sources.append(target)
        host_classes = tmp / "host-classes"
        host_classes.mkdir()
        if java_sources:
            run([javac, "-encoding", "UTF-8", "-nowarn", "-classpath", sdk, "-d", host_classes, *java_sources],
                "compile deterministic Android window/storage fixtures")
        agent = tmp / "fixture-jvm-opens.jar"
        if not args.source_only:
            with zipfile.ZipFile(agent, "w") as archive:
                archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nPremain-Class: fixture.JvmOpens\n\n")
                archive.write(host_classes / "fixture/JvmOpens.class", "fixture/JvmOpens.class")
        kt_sources = []
        for name, body in ({"SourceFixture.kt": SOURCE_MAIN} if args.source_only else KOTLIN_FIXTURES).items():
            if name == "Runtime.kt":
                runtime_source = (args.source_root / "app/src/main/java/t/mma/hooks/items/script/ScriptPluginRuntime.kt").read_text(encoding="utf-8")
                members = [extract_class(runtime_source, "ModuleScriptSession"),
                           extract_functions(runtime_source, "interpreterLock"),
                           extract_generic_function(runtime_source, "withInterpreterLock")]
                body = body.replace("/* PRODUCTION_SESSION */", "\n\n".join(members))
            target = tmp / name
            target.write_text(body, encoding="utf-8")
            kt_sources.append(target)
        compiler_cp = os.pathsep.join(map(str, jars))
        runtime_jars = [p for p in jars if p.name.startswith(("kotlin-stdlib", "kotlin-reflect", "annotations-"))]
        fixture_cp = os.pathsep.join(map(str, [host_classes, bsh, *([sdk] if sdk else []), *runtime_jars]))
        classes = tmp / "fixture-classes"
        if args.source_only:
            production = production[1:]
        run([java, "-Xmx1g", "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
             "-jvm-target", "17", "-classpath", fixture_cp, "-d", classes, *production, *kt_sources],
            "compile complete unchanged production music adapters")
        opens = [f"--add-opens=java.base/{p}=ALL-UNNAMED" for p in (
            "java.lang", "java.lang.reflect", "java.lang.invoke", "java.util", "java.util.function", "java.util.concurrent",
            "java.util.concurrent.atomic", "java.util.regex", "java.util.zip", "java.io", "java.net", "java.nio",
            "java.nio.charset", "java.text", "java.time", "java.math", "java.lang.ref")]
        agent_options = [] if args.source_only else [f"-javaagent:{agent}"]
        loader_resources = tmp / "module-resource-root"
        if not args.source_only:
            shutil.copytree(args.source_root / ASSETS, loader_resources / "assets/tiantian_music")
        main_classpath = os.pathsep.join([str(classes), fixture_cp, str(loader_resources)])
        run([java, "-Xmx1g", *opens, *agent_options, "-cp", main_classpath,
             "t.mma.hooks.items.chatinputmenu." + ("SourceFixtureKt" if args.source_only else "TiantianMusicModuleFixtureKt"), args.source_root / ASSETS, tmp / "session-root"],
             "run production source/module BeanShell regressions")
        if not args.source_only:
            run([java, "-Xmx1g", *opens, *agent_options, "-cp", os.pathsep.join([str(classes), fixture_cp]),
                 "t.mma.hooks.items.chatinputmenu.TiantianMusicPrepareFallbackFixtureKt", args.source_root / ASSETS, tmp / "fallback-root"],
                "run module-context fallback and preparation failure regressions without loader assets")
            partial_resources = tmp / "partial-resource-root/assets/tiantian_music"
            partial_resources.mkdir(parents=True)
            (partial_resources / "sound_tools_compat.java").write_text("void incomplete_loader_resource( {", encoding="utf-8")
            run([java, "-Xmx1g", *opens, *agent_options, "-cp", os.pathsep.join([str(classes), fixture_cp, str(partial_resources.parents[1])]),
                 "t.mma.hooks.items.chatinputmenu.TiantianMusicPrepareFallbackFixtureKt", args.source_root / ASSETS, tmp / "partial-fallback-root"],
                "run all-or-nothing verified fallback with partial damaged loader resources")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode)
    except (OSError, ValueError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        raise SystemExit(2)
