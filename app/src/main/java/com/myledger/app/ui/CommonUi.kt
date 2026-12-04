// ===== [공통 디자인 부품 (버튼, 입력칸, 다크모드)] =====
package com.myledger.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView

object CommonUi {

    fun dp(context: Context, v: Int): Int =
        (v * context.resources.displayMetrics.density).toInt()

    fun sp(context: Context, base: Float): Float =
        base * LedgerStorage.getFontScale(context)

    fun roundBg(context: Context, color: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(context, radiusDp).toFloat()
        }
    }

    fun getDialogTheme(isDark: Boolean): Int {
        return if (isDark) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
    }

    fun makeThemedSpinner(
        context: Context,
        isDark: Boolean,
        items: List<String>,
        selectedIndex: Int = 0
    ): Spinner {
        val textColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val dropBg = if (isDark) Color.parseColor("#1C1C1E") else Color.WHITE
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")

        val adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.textSize = sp(context, 14f)
                tv.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(textColor)
                tv.setBackgroundColor(dropBg)
                tv.textSize = sp(context, 14f)
                tv.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
                return tv
            }
        }

        return Spinner(context).apply {
            this.adapter = adapter
            background = roundBg(context, boxBg, 10)
            if (selectedIndex in items.indices) {
                setSelection(selectedIndex)
            }
        }
    }

    fun styleDialogEditText(context: Context, edit: EditText, isDark: Boolean) {
        val textColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")
        val hintColor = if (isDark) Color.parseColor("#8E8E93") else Color.parseColor("#6B7280")
        val boxBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        edit.setTextColor(textColor)
        edit.setHintTextColor(hintColor)
        edit.background = roundBg(context, boxBg, 10)
        edit.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
    }

    fun makeToggleSwitch(context: Context, isDark: Boolean, isOn: Boolean, onToggle: () -> Unit): LinearLayout {
        val trackOn = Color.parseColor("#9E2A36")
        val trackOff = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#D1D5DB")

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isOn) (Gravity.END or Gravity.CENTER_VERTICAL) else (Gravity.START or Gravity.CENTER_VERTICAL)
            background = roundBg(context, if (isOn) trackOn else trackOff, 14)
            setPadding(dp(context, 3), dp(context, 3), dp(context, 3), dp(context, 3))
            layoutParams = LinearLayout.LayoutParams(dp(context, 46), dp(context, 26))
            setOnClickListener { onToggle() }

            addView(View(context).apply {
                background = roundBg(context, Color.WHITE, 10)
                layoutParams = LinearLayout.LayoutParams(dp(context, 20), dp(context, 20))
            })
        }
    }

    fun makePillButton(
        context: Context,
        isDark: Boolean,
        label: String,
        isActive: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val activeBg = Color.parseColor("#B93844")
        val neutralBg = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        val neutralText = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#111827")

        return TextView(context).apply {
            text = if (isActive) "✓ $label" else label
            textSize = sp(context, 12f)
            gravity = Gravity.CENTER
            setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (isActive) Color.WHITE else neutralText)
            background = roundBg(context, if (isActive) activeBg else neutralBg, 18)
            setPadding(dp(context, 12), dp(context, 7), dp(context, 12), dp(context, 7))
            setOnClickListener { onClick() }
        }
    }

    fun makeDivider(context: Context, isDark: Boolean): View {
        val lineColor = if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
        return View(context).apply {
            setBackgroundColor(lineColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1)).apply {
                topMargin = dp(context, 12)
                bottomMargin = dp(context, 12)
            }
        }
    }
}
