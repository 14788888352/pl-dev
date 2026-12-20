package org.luckypray.dexkit.query.matchers

class MethodMatcher {
    lateinit var type: String
    lateinit var counts: IntRange
    lateinit var anchors: List<String>
    fun returnType(value: String) { type = value }
    fun paramCount(min: Int, max: Int) { counts = min..max }
    fun usingStrings(vararg values: String) { anchors = values.toList() }
}
