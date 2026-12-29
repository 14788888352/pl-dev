package org.luckypray.dexkit.query
class FindMethod {
    var methodMatcher = org.luckypray.dexkit.query.matchers.MethodMatcher()
    fun matcher(value: org.luckypray.dexkit.query.matchers.MethodMatcher) = apply { methodMatcher = value }
}
