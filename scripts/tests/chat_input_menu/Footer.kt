package com.tencent.mm.pluginsdk.ui.chat

import android.view.View
import android.widget.Button
import android.widget.ImageButton

class FlexEdit(parent:View): View(parent.context,parent,3) {
    private var value=""
    fun getText() = value
    fun setText(text:CharSequence) { value=text.toString() }
}

class ChatFooter(activity:android.app.Activity, old:Boolean): View(activity) {
    @JvmField val popup=FlexEdit(this)
    @JvmField var m=FlexEdit(this)
    val row=View(activity,this)
    @JvmField val n=Button(row,1)
    @JvmField val z=if (old) ImageButton(row,2) else null
    @JvmField val B=if (!old) ImageButton(row,2) else null
}
