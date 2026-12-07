package com.rhreader.app.pdf

import android.graphics.Bitmap

/**
 * Zero-copy C11 + ARM64/ARMv7 NEON SIMD JNI bridge for Smart PDF Dark Mode & Gamma-Boosted Paper Mode.
 * Safely degrades to `isAvailable = false` on JVM unit tests or builds without NDK.
 */
internal object NativeDarkMode {
  val isAvailable: Boolean =
    try {
      System.loadLibrary("rh_darkmode")
      true
    } catch (_: Throwable) {
      false
    }

  @JvmStatic
  external fun applySmartDarkMode(bitmap: Bitmap): Boolean

  @JvmStatic
  external fun applyPaperMode(bitmap: Bitmap): Boolean
}
