package org.luckypray.dexkit.query.matchers
class MethodMatcher {
    val strings = mutableListOf<String>()
    fun usingStrings(values: Collection<String>) = apply { strings += values }
}
