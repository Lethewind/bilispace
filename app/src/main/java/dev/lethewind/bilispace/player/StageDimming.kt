package dev.lethewind.bilispace.player

import dev.lethewind.bilispace.state.diagnostic
import java.lang.reflect.Method

/** SDK 6.3.4 exposes a read-only manager. Cache both successful and missing public setters. */
internal class StageDimming private constructor(
    val original: Int,
    val maximum: Int,
    private val write: (Int) -> Unit,
) {
    fun apply(level: Int) = runCatching { write(level.coerceIn(original, maximum)) }.isSuccess
    fun restore() = apply(original)

    companion object {
        private val setters = mutableMapOf<Class<*>, Method?>()

        @Synchronized
        private fun setter(type: Class<*>): Method? {
            if (type in setters) return setters[type]
            val result = runCatching {
                type.methods.firstOrNull {
                    it.name in setOf("setImmersionLevel", "setCurrentImmersionLevel") &&
                        it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
                }
            }
            val method = result.getOrNull()
            setters[type] = method
            diagnostic("stage dimming writable=${method != null}", result.exceptionOrNull())
            return method
        }

        fun connect(manager: Any?, level: Int, maximum: Int): StageDimming? {
            if (manager == null || level !in 0 until maximum) return null
            val setter = setter(manager.javaClass) ?: return null
            return StageDimming(level, maximum) { check(setter.invoke(manager, it) != false) }
        }
    }
}
