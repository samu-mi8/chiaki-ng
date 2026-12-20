// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common.ext

import android.app.Activity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

/**
 * Lays the activity out behind the system bars on every API level. Android 15 does this anyway
 * for apps targeting SDK 35, so doing it everywhere keeps the inset handling below the only
 * code path, instead of having pre-15 devices resize the window on top of it.
 */
fun Activity.drawBehindSystemBars()
{
	WindowCompat.setDecorFitsSystemWindows(window, false)
}

/**
 * Adds the system bar and display cutout insets to the view's padding on the given sides,
 * on top of the padding from the layout. With [ime], the bottom padding also makes room for
 * the keyboard, which replaces adjustResize once the app draws behind the system bars.
 */
fun View.padForSystemBars(
	left: Boolean = true,
	top: Boolean = true,
	right: Boolean = true,
	bottom: Boolean = true,
	ime: Boolean = false)
{
	val initialLeft = paddingLeft
	val initialTop = paddingTop
	val initialRight = paddingRight
	val initialBottom = paddingBottom
	ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
		val bottomInset = if(ime) max(bars.bottom, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom) else bars.bottom
		view.setPadding(
			initialLeft + if(left) bars.left else 0,
			initialTop + if(top) bars.top else 0,
			initialRight + if(right) bars.right else 0,
			initialBottom + if(bottom) bottomInset else 0)
		insets
	}
	ViewCompat.requestApplyInsets(this)
}
