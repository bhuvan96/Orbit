package com.orbit.launcher.core

import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/**
 * Reusable 120Hz Material 3 Expressive spring physics helpers.
 * Cancels any competing spring on the same property before starting a new one.
 */
object SpringPhysics {

    private const val TAG_BASE = 0x4F524200

    fun cancel(view: View, property: DynamicAnimation.ViewProperty) {
        val tagKey = TAG_BASE + property.hashCode() and 0x7FFFFFFF
        (view.getTag(tagKey) as? SpringAnimation)?.cancel()
    }

    fun animate(
        view: View,
        property: DynamicAnimation.ViewProperty,
        target: Float,
        dampingRatio: Float = SpringForce.DAMPING_RATIO_NO_BOUNCY,
        stiffness: Float = SpringForce.STIFFNESS_MEDIUM,
        startVelocity: Float = 0f,
        onUpdate: ((Float) -> Unit)? = null,
        onEnd: ((Boolean) -> Unit)? = null
    ): SpringAnimation {
        val tagKey = TAG_BASE + property.hashCode() and 0x7FFFFFFF
        (view.getTag(tagKey) as? SpringAnimation)?.cancel()

        val anim = SpringAnimation(view, property, target).apply {
            spring = SpringForce(target).apply {
                this.dampingRatio = dampingRatio
                this.stiffness = stiffness
            }
            if (startVelocity != 0f) setStartVelocity(startVelocity)
            if (onUpdate != null) {
                addUpdateListener { _, value, _ -> onUpdate(value) }
            }
            if (onEnd != null) {
                addEndListener { _, canceled, _, _ -> onEnd(canceled) }
            }
        }
        view.setTag(tagKey, anim)
        anim.start()
        return anim
    }

    fun pressDown(view: View) {
        animate(
            view,
            DynamicAnimation.SCALE_X,
            0.92f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        animate(
            view,
            DynamicAnimation.SCALE_Y,
            0.92f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_HIGH
        )
    }

    fun releaseBounce(view: View) {
        animate(
            view,
            DynamicAnimation.SCALE_X,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        animate(
            view,
            DynamicAnimation.SCALE_Y,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
    }

    fun animateFloat(
        start: Float,
        target: Float,
        dampingRatio: Float = SpringForce.DAMPING_RATIO_NO_BOUNCY,
        stiffness: Float = SpringForce.STIFFNESS_MEDIUM,
        onUpdate: (Float) -> Unit,
        onEnd: (() -> Unit)? = null
    ): SpringAnimation {
        var current = start
        val holder = object {
            var value: Float
                get() = current
                set(v) {
                    current = v
                    onUpdate(v)
                }
        }
        val prop = object : FloatPropertyCompat<Any>("float") {
            override fun getValue(obj: Any?): Float = holder.value
            override fun setValue(obj: Any?, value: Float) {
                holder.value = value
            }
        }
        return SpringAnimation(holder, prop, target).apply {
            spring = SpringForce(target).apply {
                this.dampingRatio = dampingRatio
                this.stiffness = stiffness
            }
            if (onEnd != null) {
                addEndListener { _, _, _, _ -> onEnd() }
            }
            start()
        }
    }
}
