package com.orbit.launcher.core

import android.animation.ValueAnimator
import android.view.View
import androidx.annotation.IdRes
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R

/**
 * Reusable 120Hz Material 3 Expressive spring physics helpers.
 * Cancels any competing spring on the same property before starting a new one,
 * using valid Android resource IDs for View tags.
 */
object SpringPhysics {

    private class SpringTag(
        val anim: SpringAnimation,
        var updateListener: DynamicAnimation.OnAnimationUpdateListener? = null,
        var endListener: DynamicAnimation.OnAnimationEndListener? = null
    ) {
        fun stripUserListeners() {
            updateListener?.let { anim.removeUpdateListener(it) }
            updateListener = null
            endListener?.let { anim.removeEndListener(it) }
            endListener = null
        }
    }

    @IdRes
    internal fun tagIdFor(property: DynamicAnimation.ViewProperty): Int = when (property) {
        DynamicAnimation.ALPHA -> R.id.orbit_spring_alpha
        DynamicAnimation.TRANSLATION_X -> R.id.orbit_spring_translation_x
        DynamicAnimation.TRANSLATION_Y -> R.id.orbit_spring_translation_y
        DynamicAnimation.TRANSLATION_Z -> R.id.orbit_spring_translation_z
        DynamicAnimation.SCALE_X -> R.id.orbit_spring_scale_x
        DynamicAnimation.SCALE_Y -> R.id.orbit_spring_scale_y
        DynamicAnimation.ROTATION -> R.id.orbit_spring_rotation
        DynamicAnimation.ROTATION_X -> R.id.orbit_spring_rotation_x
        DynamicAnimation.ROTATION_Y -> R.id.orbit_spring_rotation_y
        DynamicAnimation.X -> R.id.orbit_spring_x
        DynamicAnimation.Y -> R.id.orbit_spring_y
        DynamicAnimation.Z -> R.id.orbit_spring_z
        DynamicAnimation.SCROLL_X -> R.id.orbit_spring_scroll_x
        DynamicAnimation.SCROLL_Y -> R.id.orbit_spring_scroll_y
        else -> R.id.orbit_spring_other
    }

    private fun extractTag(view: View, tagKey: Int): SpringTag? = view.getTag(tagKey) as? SpringTag

    fun cancel(view: View, property: DynamicAnimation.ViewProperty) {
        val tagKey = tagIdFor(property)
        val tag = extractTag(view, tagKey) ?: return
        view.setTag(tagKey, null)
        tag.anim.cancel()
        tag.stripUserListeners()
    }

    fun resetTransforms(view: View) {
        cancel(view, DynamicAnimation.SCALE_X)
        cancel(view, DynamicAnimation.SCALE_Y)
        cancel(view, DynamicAnimation.TRANSLATION_X)
        cancel(view, DynamicAnimation.TRANSLATION_Y)
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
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
        val tagKey = tagIdFor(property)
        extractTag(view, tagKey)?.let { prev ->
            view.setTag(tagKey, null)
            prev.anim.cancel()
            prev.stripUserListeners()
        }

        if (!areAnimatorsEnabledSafe()) {
            property.setValue(view, target)
            onUpdate?.invoke(target)
            onEnd?.invoke(false)
            return SpringAnimation(view, property, target)
        }

        val anim = SpringAnimation(view, property, target).apply {
            spring = SpringForce(target).apply {
                this.dampingRatio = dampingRatio
                this.stiffness = stiffness
            }
            if (startVelocity != 0f) setStartVelocity(startVelocity)
        }
        val tag = SpringTag(anim)
        if (onUpdate != null) {
            val ul = DynamicAnimation.OnAnimationUpdateListener { _, value, _ -> onUpdate(value) }
            tag.updateListener = ul
            anim.addUpdateListener(ul)
        }
        val el = DynamicAnimation.OnAnimationEndListener { _, canceled, _, _ ->
            if (view.getTag(tagKey) === tag) {
                view.setTag(tagKey, null)
            }
            tag.stripUserListeners()
            onEnd?.invoke(canceled)
        }
        tag.endListener = el
        anim.addEndListener(el)

        view.setTag(tagKey, tag)
        anim.start()
        return anim
    }

    /**
     * Updates an in-flight spring to [target] without canceling or zeroing velocity,
     * keeping rapid drag/landing retargets instantaneous and butter-smooth at 120Hz.
     * Strips any previously attached user listeners so stale dismissal callbacks never fire.
     */
    fun animateRetargetable(
        view: View,
        property: DynamicAnimation.ViewProperty,
        target: Float,
        dampingRatio: Float = SpringForce.DAMPING_RATIO_NO_BOUNCY,
        stiffness: Float = 1600f
    ): SpringAnimation {
        val tagKey = tagIdFor(property)
        val existing = extractTag(view, tagKey)
        if (!areAnimatorsEnabledSafe()) {
            if (existing != null) {
                view.setTag(tagKey, null)
                existing.anim.cancel()
                existing.stripUserListeners()
            }
            property.setValue(view, target)
            return SpringAnimation(view, property, target)
        }
        if (existing != null && existing.anim.isRunning) {
            existing.stripUserListeners()
            val cleanup = DynamicAnimation.OnAnimationEndListener { _, _, _, _ ->
                if (view.getTag(tagKey) === existing) {
                    view.setTag(tagKey, null)
                }
                existing.stripUserListeners()
            }
            existing.endListener = cleanup
            existing.anim.addEndListener(cleanup)
            existing.anim.spring.dampingRatio = dampingRatio
            existing.anim.spring.stiffness = stiffness
            existing.anim.animateToFinalPosition(target)
            return existing.anim
        }
        return animate(
            view = view,
            property = property,
            target = target,
            dampingRatio = dampingRatio,
            stiffness = stiffness
        )
    }

    private fun areAnimatorsEnabledSafe(): Boolean =
        runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)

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
                addEndListener { _, canceled, _, _ ->
                    if (!canceled) onEnd()
                }
            }
            start()
        }
    }
}
