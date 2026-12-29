package dev.lethewind.bilispace.cinema

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView

/** The key-up belongs to the wake gesture even if the controls have appeared in between. */
internal class CinemaWakeKeys {
    private var pressed: Int? = null

    fun handle(event: KeyEvent, hidden: Boolean, wake: () -> Unit): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_UP && pressed == code) {
            pressed = null
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount != 0) return pressed == code
        if (!hidden) return false
        when (code) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                pressed = code
                wake()
                return true
            }
            else -> return false
        }
    }
}

/** Only the panel owns these Surface wrappers. TextureView releases the underlying SurfaceTexture. */
internal class CinemaPanelView(
    context: Context,
    private val available: (Surface) -> Unit,
    private val updated: (Surface) -> Unit,
    private val detached: (Surface) -> Unit,
    private val failed: (Exception) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var texture: SurfaceTexture? = null
    private var target: Surface? = null
    private val keys = CinemaWakeKeys()
    var wakeWhenHidden: (() -> Unit)? = null
        set(value) {
            field = value
            isClickable = value != null
            if (value != null && hasWindowFocus()) requestFocus()
        }

    init {
        isOpaque = false
        surfaceTextureListener = this
        isFocusableInTouchMode = true
        setOnClickListener { wakeWhenHidden?.invoke() }
        isClickable = false
        setOnKeyListener { _, _, event ->
            keys.handle(event, wakeWhenHidden != null) { wakeWhenHidden?.invoke() }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && wakeWhenHidden != null) requestFocus()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (texture === this.texture) return
        releaseTarget()
        try {
            val surface = Surface(texture)
            this.texture = texture
            target = surface
            check(surface.isValid)
            available(surface)
        } catch (e: Exception) {
            releaseTarget()
            failed(e)
        }
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (texture === this.texture) target?.let(updated)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (texture === this.texture) releaseTarget()
        return true
    }

    fun release() {
        wakeWhenHidden = null
        surfaceTextureListener = null
        releaseTarget()
    }

    private fun releaseTarget() {
        val surface = target ?: return
        texture = null
        target = null
        try {
            detached(surface)
        } finally {
            surface.release()
        }
    }
}
