package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.textfield.TextInputLayout
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.server.VisualConfigEditor
import com.miku.ray.util.ImportConfirmation
import com.miku.ray.ui.server.ProfileGroupPicker
import com.mikubox.mihomo.core.MihomoAdvancedSettingsFragment
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.profile.MihomoProfileStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Implements(com.qmdeve.blurview.BlurNative::class)
class ProgrammaticDialogsShadowBlurNative {
    private var rounds = 2

    @Implementation
    fun prepare(bitmap: Bitmap?, radius: Float): Boolean = true

    @Implementation
    fun setBlurRounds(blurRounds: Int) {
        rounds = blurRounds.coerceIn(1, 15)
    }

    @Implementation
    fun getBlurRounds(): Int = rounds
}

@Implements(MihomoCore::class)
class ProgrammaticDialogsShadowMihomoCore {
    @Implementation
    fun evaluateScript(config: String, source: String): JSONObject {
        val payload = ProgrammaticDialogsShadowMihomoCoreState.nextPayload.get()
        return JSONObject().put("mode", "rule").put("preview", payload)
    }
}

object ProgrammaticDialogsShadowMihomoCoreState {
    val nextPayload = AtomicReference("ok")
}

class ProgrammaticDialogsHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppThemeBase)
        super.onCreate(savedInstanceState)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [
        UiFeedbackShadowMmkv::class,
        ProgrammaticDialogsShadowBlurNative::class,
        ProgrammaticDialogsShadowMihomoCore::class,
    ],
    instrumentedPackages = ["com.mikubox.mihomo.test.programmatic_dialogs"],
)
class ProgrammaticDialogsTest {
    private lateinit var context: Application
    private var hostController: ActivityController<ProgrammaticDialogsHostActivity>? = null
    private var mainController: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        ProgrammaticDialogsShadowMihomoCoreState.nextPayload.set("ok")
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
    }

    @After
    fun tearDown() {
        hostController?.pause()?.stop()?.destroy()
        hostController = null
        mainController?.pause()?.stop()?.destroy()
        mainController = null
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun automationScriptNameAndResultDialogsUseOutlinedInputsScrollableOutputAndBlur() {
        MihomoProfileStore.create(context, "Preview", MihomoProfileStore.activeConfig(context))
        val host = hostActivity()
        val fragment = hostAdvancedPreferences(host)

        fragment.findPreference<Preference>("script.source")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val scriptDialog = latestAlert()
        assertOutlinedInputs(scriptDialog, "Script editor")
        assertBlur(host, "Script editor")

        ProgrammaticDialogsShadowMihomoCoreState.nextPayload.set("x".repeat(4000))
        scriptDialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        waitUntil("Script result dialog did not appear") {
            shadowOf(Looper.getMainLooper()).idle()
            val latest = ShadowDialog.getLatestDialog()
            latest is AlertDialog && latest !== scriptDialog && latest.isShowing
        }
        val resultDialog = latestAlert()
        val resultScroll = findScrollable(resultDialog.window?.decorView)
        assertNotNull("Long script results must use a bounded scrollable container", resultScroll)
        val resultText = collectTextViews(resultDialog.window?.decorView).firstOrNull {
            it.text?.contains("xxxx") == true
        }
        assertNotNull("Result dialog must show the evaluated script output", resultText)
        assertTrue("Script result text must be selectable", resultText!!.isTextSelectable)
        assertBlur(host, "Script result")
        resultDialog.dismiss()
        scriptDialog.dismiss()
        ShadowDialog.reset()

        fragment.findPreference<Preference>("script.library")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val libraryDialog = latestAlert()
        assertBlur(host, "Script library")
        libraryDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val nameDialog = latestAlert()
        assertOutlinedInputs(nameDialog, "Script name")
        assertBlur(host, "Script name")
        nameDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Cancel must dismiss the script name dialog", nameDialog.isShowing)
    }

    @Test
    fun visualConfigEditorDialogsUseLocalizedOutlinedInputsAndBlur() {
        val host = hostActivity()
        val editor = VisualConfigEditor(host) {}
        host.setContentView(editor)
        editor.load(
            """
            mixed-port: 7890
            rules:
              - DOMAIN,example.com,DIRECT
            """.trimIndent(),
        )

        val mixedPort = host.getString(R.string.profile_editor_mixed_port)
        findClickableByContentDescriptionPrefix(editor, "$mixedPort,").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val fieldDialog = latestAlert()
        assertEnglishDialogCopy(fieldDialog, "Field editor")
        assertOutlinedInputs(fieldDialog, "Field editor")
        assertBlur(host, "Field editor")
        fieldDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowDialog.reset()

        val rulesLabel = host.getString(R.string.profile_section_rules)
        findClickableByContentDescriptionPrefix(editor, "$rulesLabel,").performClick()
        findClickableByContentDescriptionPrefix(editor, "DOMAIN,").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val ruleDialog = latestAlert()
        assertEnglishDialogCopy(ruleDialog, "Rule editor")
        assertOutlinedInputs(ruleDialog, "Rule editor")
        assertTrue("Rule editor must expose three outlined inputs", collectInputLayouts(ruleDialog.window?.decorView).size >= 3)
        assertBlur(host, "Rule editor")
        ruleDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowDialog.reset()

        findButtonByText(editor, rulesLabel).performClick()
        findButtonByText(editor, host.getString(R.string.profile_editor_add_field)).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val addDialog = latestAlert()
        assertEnglishDialogCopy(addDialog, "Add field")
        assertOutlinedInputs(addDialog, "Add field")
        assertTrue("Add-field dialog must wrap both inputs", collectInputLayouts(addDialog.window?.decorView).size >= 2)
        assertBlur(host, "Add field")
        addDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun visualConfigEditorDialogsResolveChineseCopyInZhCn() {
        val host = hostActivity()
        val editor = VisualConfigEditor(host) {}
        host.setContentView(editor)
        editor.load("mixed-port: 7890")

        val mixedPort = host.getString(R.string.profile_editor_mixed_port)
        findClickableByContentDescriptionPrefix(editor, "$mixedPort,").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val fieldDialog = latestAlert()
        val fieldCopy = dialogCopy(fieldDialog)
        assertTrue(
            "zh-rCN field dialog must resolve Chinese copy, was $fieldCopy",
            fieldCopy.any { containsHan(it) },
        )
        fieldDialog.dismiss()
    }

    @Test
    fun profileGroupPickerImportConfirmationAndMainAddMenuApplyBlurAndKeepActions() {
        val host = hostActivity()
        val created = AtomicBoolean(false)
        ProfileGroupPicker.create(host) { created.set(true) }
        shadowOf(Looper.getMainLooper()).idle()
        val createDialog = latestAlert()
        assertOutlinedInputs(createDialog, "Create group")
        assertBlur(host, "Create group")
        createDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Cancel must not create a group", created.get())
        ShadowDialog.reset()

        val accepted = AtomicReference<Boolean?>(null)
        ImportConfirmation.ask(host, "https://provider.example/sub.yaml") { accepted.set(it) }
        shadowOf(Looper.getMainLooper()).idle()
        val importDialog = latestAlert()
        assertBlur(host, "Import confirmation")
        importDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Cancel must reject the import", false, accepted.get())
        ShadowDialog.reset()

        ImportConfirmation.ask(host, "https://provider.example/sub.yaml") { accepted.set(it) }
        shadowOf(Looper.getMainLooper()).idle()
        latestAlert().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Confirm must accept the import", true, accepted.get())

        mainController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val main = mainController!!.get()
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
        main.findViewById<View>(R.id.btn_add_sub).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val addMenu = latestAlert()
        assertBlur(main, "Main add menu")
        val items = addMenu.listView
        assertNotNull("Add menu must keep its action list", items)
        assertEquals(3, items.adapter.count)
        assertEquals(main.getString(R.string.menu_add_subscription), items.adapter.getItem(0).toString())
        addMenu.dismiss()
    }

    private fun hostActivity(): ProgrammaticDialogsHostActivity {
        hostController?.pause()?.stop()?.destroy()
        hostController = Robolectric.buildActivity(ProgrammaticDialogsHostActivity::class.java).setup()
        return hostController!!.get()
    }

    private fun hostAdvancedPreferences(host: FragmentActivity): PreferenceFragmentCompat {
        val fragment = MihomoAdvancedSettingsFragment()
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment
    }

    private fun latestAlert(): AlertDialog {
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("Expected a dialog to be showing", dialog)
        assertTrue(dialog is AlertDialog)
        assertTrue(dialog.isShowing)
        return dialog as AlertDialog
    }

    private fun assertOutlinedInputs(dialog: AlertDialog, label: String) {
        val layouts = collectInputLayouts(dialog.window?.decorView)
        assertTrue("$label must wrap inputs in TextInputLayout", layouts.isNotEmpty())
        val minOutlinedPadding = (16f * dialog.context.resources.displayMetrics.density).toInt()
        layouts.forEach { layout ->
            assertEquals(
                "$label must use outlined TextInputLayout",
                TextInputLayout.BOX_BACKGROUND_OUTLINE,
                layout.boxBackgroundMode,
            )
            assertTrue(
                "$label outlined box must have rounded corners, was ${layout.boxCornerRadiusTopStart}",
                layout.boxCornerRadiusTopStart > 0f,
            )
            assertTrue(
                "$label outlined box must have a visible stroke, was ${layout.boxStrokeWidth}",
                layout.boxStrokeWidth > 0,
            )
            val boxBackground = outlinedBoxBackground(layout)
            assertNotNull("$label outlined TextInputLayout must create a box background", boxBackground)
            val edit = layout.editText
            assertNotNull("$label outlined field must contain an edit text", edit)
            assertNotNull(
                "$label must apply the outlined box to the edit text instead of leaving the underline",
                edit!!.background,
            )
            assertFalse(
                "$label edit text still uses the default underline background ${edit.background?.javaClass?.name}",
                edit.background is InsetDrawable,
            )
            assertTrue(
                "$label edit text must use outlined Material padding, padStart=${edit.paddingStart}",
                edit.paddingStart >= minOutlinedPadding,
            )
        }
        assertTrue("$label must keep an editable field", collectEditTexts(dialog.window?.decorView).isNotEmpty())
    }

    private fun outlinedBoxBackground(layout: TextInputLayout): Any? {
        val method = TextInputLayout::class.java.getDeclaredMethod("getBoxBackground")
        method.isAccessible = true
        return method.invoke(layout)
    }

    private fun assertBlur(activity: FragmentActivity, label: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val hostDecor = activity.window.decorView as ViewGroup
        assertNotNull(
            "$label must apply WindowBlurUtils overlay",
            hostDecor.findViewById<View>(BLUR_OVERLAY_ID),
        )
    }

    private fun assertEnglishDialogCopy(dialog: AlertDialog, label: String) {
        val copy = dialogCopy(dialog)
        assertTrue("$label must expose title or labels", copy.isNotEmpty())
        copy.forEach { text ->
            assertFalse("$label still shows Chinese copy in the default locale: $text", containsHan(text))
        }
    }

    private fun dialogCopy(dialog: AlertDialog): List<String> {
        val texts = collectTextViews(dialog.window?.decorView).mapNotNull { view ->
            sequenceOf(view.text, view.hint, (view.parent as? TextInputLayout)?.hint)
                .mapNotNull { it?.toString()?.trim() }
                .firstOrNull { it.isNotEmpty() }
        }
        val title = shadowOf(dialog).title?.toString()?.trim().orEmpty()
        return (listOf(title) + texts).filter { it.isNotEmpty() }.distinct()
    }

    private fun containsHan(text: String): Boolean =
        text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError(message)
    }

    private fun findClickableByContentDescriptionPrefix(root: View, prefix: String): View {
        fun walk(view: View): View? {
            if (view.isClickable && view.contentDescription?.toString()?.startsWith(prefix) == true) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return walk(root) ?: throw AssertionError("No clickable view with contentDescription starting with '$prefix'")
    }

    private fun findButtonByText(root: View, label: String): Button {
        fun walk(view: View): Button? {
            if (view is Button && view.text?.toString() == label) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return walk(root) ?: throw AssertionError("No Button with text '$label'")
    }

    private fun collectInputLayouts(root: View?): List<TextInputLayout> {
        root ?: return emptyList()
        val out = mutableListOf<TextInputLayout>()
        fun walk(view: View) {
            if (view is TextInputLayout) out += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
        }
        walk(root)
        return out
    }

    private fun collectEditTexts(root: View?): List<EditText> {
        root ?: return emptyList()
        val out = mutableListOf<EditText>()
        fun walk(view: View) {
            if (view is EditText) out += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
        }
        walk(root)
        return out
    }

    private fun collectTextViews(root: View?): List<TextView> {
        root ?: return emptyList()
        val out = mutableListOf<TextView>()
        fun walk(view: View) {
            if (view is TextView) out += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
        }
        walk(root)
        return out
    }

    private fun findScrollable(root: View?): NestedScrollView? {
        root ?: return null
        fun walk(view: View): NestedScrollView? {
            if (view is NestedScrollView) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return walk(root)
    }

    companion object {
        private const val BLUR_OVERLAY_ID = 2100000000
    }
}
