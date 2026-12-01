// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import com.product.ui.ProductTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.govorun.keyboard.ui.KeyboardTemplate
import ru.govorun.keyboard.ui.KeyboardTemplates
import ru.govorun.keyboard.ui.KeyboardToolViews
import ru.govorun.keyboard.ui.MAX_CLIPBOARD_TEXT
import ru.govorun.keyboard.ui.MAX_TEMPLATE_ALIAS

class KeyboardTemplateActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var draft: Draft? = null
    private var firstField: EditText? = null
    private var openedKeyboard = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val input = pending ?: run { finish(); return }
        draft = input
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        showSheet(input)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !openedKeyboard) {
            val field = firstField ?: return
            openedKeyboard = true
            field.post { getSystemService(InputMethodManager::class.java)?.showSoftInput(field, 0) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (isFinishing && pending === draft) {
            pending = null
            draft?.closed?.invoke()
        }
        super.onDestroy()
    }

    private fun showSheet(input: Draft) {
        val ui = KeyboardToolViews(this)
        val shape = ui.px(ProductTokens.Radius.Card).toFloat()
        val panel = ui.column().apply {
            setPadding(ui.inset, ui.gap, ui.inset, ui.inset)
            background = GradientDrawable().apply {
                setColor(ui.palette.background)
                cornerRadii = floatArrayOf(shape, shape, shape, shape, 0f, 0f, 0f, 0f)
            }
        }
        val header = ui.row()
        val title = when {
            input.updateRecent != null -> R.string.keyboard_clipboard_edit
            input.id == null -> R.string.keyboard_template_new
            else -> R.string.keyboard_template_edit
        }
        ui.addFlexible(header, ui.title(getString(title)))
        ui.addIcon(header, ui.icon(R.drawable.ic_close, android.R.string.cancel, click = ::finish))
        panel.addView(header)

        val body = ui.column()
        val text = field(ui, R.string.keyboard_template_text, input.text, MAX_CLIPBOARD_TEXT, multiline = true)
        body.addView(text, LinearLayout.LayoutParams(-1, -2))
        val alias = if (input.updateRecent == null) {
            field(ui, R.string.keyboard_template_alias_optional, input.alias, MAX_TEMPLATE_ALIAS, multiline = false).also {
                body.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.gap })
                body.addView(ui.text(getString(R.string.keyboard_template_alias_hint), 13f).apply {
                    setTextColor(ui.palette.muted)
                    setPadding(0, ui.gap, 0, 0)
                })
            }
        } else null
        val message = ui.text("").apply { visibility = View.GONE; setPadding(0, ui.gap, 0, 0) }
        body.addView(message)
        panel.addView(ScrollView(this).apply { addView(body); isFillViewport = false }, LinearLayout.LayoutParams(-1, -2))

        var busy = false
        val save = ui.icon(R.drawable.ic_done, R.string.keyboard_template_save) {}.apply {
            isEnabled = input.text.isNotBlank()
        }
        save.setOnClickListener {
            if (busy || text.text.isBlank()) return@setOnClickListener
            val value = text.text.toString()
            val shortcut = alias?.text?.toString().orEmpty()
            busy = true
            save.isEnabled = false
            text.isEnabled = false
            alias?.isEnabled = false
            scope.launch {
                val result = if (input.updateRecent != null) {
                    if (input.updateRecent.invoke(value)) KeyboardTemplates.Save.SAVED else KeyboardTemplates.Save.MISSING
                } else withContext(Dispatchers.IO) {
                    runCatching { KeyboardTemplates.get(this@KeyboardTemplateActivity).save(input.id, value, shortcut) }.getOrNull()
                }
                if (result == KeyboardTemplates.Save.SAVED) {
                    finish()
                    return@launch
                }
                val label = when (result) {
                    KeyboardTemplates.Save.INVALID -> R.string.keyboard_template_alias_invalid
                    KeyboardTemplates.Save.ALIAS_TAKEN -> R.string.keyboard_template_alias_taken
                    KeyboardTemplates.Save.FULL -> R.string.keyboard_template_full
                    else -> R.string.keyboard_template_failed
                }
                message.setText(label)
                message.visibility = View.VISIBLE
                busy = false
                save.isEnabled = true
                text.isEnabled = true
                alias?.isEnabled = true
            }
        }
        ui.addIcon(header, save)
        text.track { input.text = it; save.isEnabled = !busy && it.isNotBlank(); message.visibility = View.GONE }
        alias?.track { input.alias = it; message.visibility = View.GONE }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(97, 0, 0, 0))
            addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        setContentView(root)
        firstField = text
        text.requestFocus()
    }

    private fun field(ui: KeyboardToolViews, label: Int, value: String, limit: Int, multiline: Boolean) =
        EditText(this).apply {
            val mode = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            inputType = if (multiline) mode or InputType.TYPE_TEXT_FLAG_MULTI_LINE else mode
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                if (multiline) EditorInfo.IME_FLAG_NO_ENTER_ACTION else EditorInfo.IME_ACTION_DONE
            setHint(label)
            setText(value)
            setSelection(length())
            textSize = 16f
            typeface = ui.typeface
            setTextColor(ui.palette.text)
            setHintTextColor(ui.palette.muted)
            setPadding(ui.gap, ui.gap, ui.gap, ui.gap)
            background = Appearance.background(ui.palette.key, ui.px(ProductTokens.Radius.Md).toFloat())
            filters = arrayOf(InputFilter.LengthFilter(limit))
            minLines = if (multiline) 3 else 1
            maxLines = if (multiline) 5 else 1
            gravity = Gravity.TOP or Gravity.START
        }

    private fun EditText.track(update: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) = update(text?.toString().orEmpty())
        })
    }

    private data class Draft(
        val id: String?, var text: String, var alias: String,
        val updateRecent: ((String) -> Boolean)?, val closed: () -> Unit,
    )

    companion object {
        private var pending: Draft? = null

        internal fun open(context: Context, template: KeyboardTemplate?, text: String = "", closed: () -> Unit): Boolean =
            launch(context, Draft(template?.id, template?.text ?: text, template?.alias.orEmpty(), null, closed))

        internal fun editRecent(context: Context, text: String, update: (String) -> Boolean): Boolean =
            launch(context, Draft(null, text, "", update) {})

        private fun launch(context: Context, draft: Draft): Boolean {
            if (pending != null) return false
            pending = draft
            return try {
                context.startActivity(Intent(context, KeyboardTemplateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: RuntimeException) {
                pending = null
                false
            }
        }
    }
}
