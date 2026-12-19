package com.nova.cursor

/** Bridge to the Rust core (rust/src/lib.rs). Primitives only. */
object NativeCore {
    init {
        System.loadLibrary("cursorcore")
    }

    external fun nativeRender(sizePx: Int, outline: Int): Int
    external fun nativePixel(index: Int): Int
    external fun nativeHotX(): Float
    external fun nativeHotY(): Float
    external fun nativeSetSmoothMs(ms: Float)
    external fun nativeSnap(x: Float, y: Float)
    external fun nativeTarget(x: Float, y: Float)
    external fun nativeStep(dtMs: Float): Int
    external fun nativeX(): Float
    external fun nativeY(): Float
}
