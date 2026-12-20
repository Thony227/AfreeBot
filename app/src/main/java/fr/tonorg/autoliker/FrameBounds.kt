package fr.tonorg.autoliker

import android.graphics.Rect

/** Immutable integer bounds in the coordinate space of one screenshot frame. */
data class FrameBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun containsCenterOf(other: FrameBounds): Boolean {
        val centerX = other.left + (other.right - other.left) / 2
        val centerY = other.top + (other.bottom - other.top) / 2
        return centerX >= left && centerX < right && centerY >= top && centerY < bottom
    }

    fun toRect(): Rect = Rect(left, top, right, bottom)
}
