package com.rhreader.app

/**
 * Three-tier reading appearance system:
 * - WHITE: Crisp pure gallery white paper (always the default when opening any file).
 * - PAPER: Warm archival ivory book paper (#F5EDE0) with matte espresso ink for long reading comfort.
 * - DARK:  C11 + ARM NEON image-preserving obsidian dark mode.
 */
enum class ReadingMode {
  WHITE,
  PAPER,
  DARK,
}
