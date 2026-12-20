package org.luckypray.dexkit.query

import org.luckypray.dexkit.query.matchers.MethodMatcher

class FindMethod {
    lateinit var matcher: MethodMatcher
    fun matcher(value: MethodMatcher) { matcher = value }
}
