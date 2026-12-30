package com.mikubox.mihomo

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.miku.ray.R
import com.miku.ray.ui.server.VisualConfigEditor
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = TestAngApplication::class)
class L10nAndPluralsTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @Test
    fun chineseRuntimeTitlesDoNotLeakStorageKeys() {
        val zh = localized(Locale.SIMPLIFIED_CHINESE)
        val titles = listOf(
            R.string.mihomo_append_system,
            R.string.mihomo_filter_country,
            R.string.mihomo_filter_geosite,
            R.string.mihomo_filter_domain,
            R.string.mihomo_allow_bypass,
            R.string.mihomo_ipv6_inbound,
            R.string.mihomo_proxy_exclusions,
        ).map { zh.getString(it) }

        titles.forEach { title ->
            assertFalse("Chinese title leaks dns.: $title", title.contains("dns."))
            assertFalse("Chinese title leaks vpn.: $title", title.contains("vpn."))
            assertFalse("Chinese title leaks separator: $title", title.contains("·"))
        }
        assertEquals("追加系统 DNS", titles[0])
        assertEquals("备用 DNS 过滤地区", titles[1])
        assertEquals("备用 DNS 站点分类", titles[2])
        assertEquals("备用 DNS 域名过滤", titles[3])
        assertEquals("允许应用绕过 VPN", titles[4])
        assertEquals("接管 IPv6 流量", titles[5])
        assertEquals("系统代理绕过域名", titles[6])
    }

    @Test
    fun indonesianAndRussianDnsTitlesDoNotLeakStorageKeys() {
        val dnsTitles = listOf(
            R.string.mihomo_setting_dns_cache_algorithm,
            R.string.mihomo_setting_dns_default_nameserver,
            R.string.mihomo_setting_dns_direct_nameserver,
            R.string.mihomo_setting_dns_direct_nameserver_follow_policy,
            R.string.mihomo_setting_dns_enhanced_mode,
            R.string.mihomo_setting_dns_fake_ip_filter,
            R.string.mihomo_setting_dns_fake_ip_range,
            R.string.mihomo_setting_dns_fallback,
            R.string.mihomo_setting_dns_ipv6,
            R.string.mihomo_setting_dns_nameserver,
            R.string.mihomo_setting_dns_prefer_h3,
            R.string.mihomo_setting_dns_proxy_server_nameserver,
            R.string.mihomo_setting_dns_respect_rules,
            R.string.mihomo_setting_dns_use_hosts,
            R.string.mihomo_setting_dns_use_system_hosts,
        )
        for (locale in listOf(Locale.forLanguageTag("id"), Locale.forLanguageTag("ru"))) {
            val localized = localized(locale)
            dnsTitles.forEach { id ->
                val title = localized.getString(id)
                assertFalse("$locale DNS title leaks key: $title", title.contains("dns.") || title.contains("dns-") || title.contains("vpn."))
                assertFalse("$locale DNS title leaks separator: $title", title.contains("·"))
            }
        }
    }

    @Test
    fun profileEditorItemsUseLocalePlurals() {
        assertEquals("0 entries", quantity(Locale.ENGLISH, "profile_editor_items", 0))
        assertEquals("1 entry", quantity(Locale.ENGLISH, "profile_editor_items", 1))
        assertEquals("2 entries", quantity(Locale.ENGLISH, "profile_editor_items", 2))
        assertEquals("1 个条目", quantity(Locale.SIMPLIFIED_CHINESE, "profile_editor_items", 1))
        assertEquals("1 entri", quantity(Locale.forLanguageTag("id"), "profile_editor_items", 1))
        assertEquals("1 запись", quantity(Locale.forLanguageTag("ru"), "profile_editor_items", 1))
        assertEquals("2 записи", quantity(Locale.forLanguageTag("ru"), "profile_editor_items", 2))
        assertEquals("5 записей", quantity(Locale.forLanguageTag("ru"), "profile_editor_items", 5))
    }

    @Test
    fun profileEditorFieldsUseLocalePlurals() {
        assertEquals("1 field", quantity(Locale.ENGLISH, "profile_editor_fields", 1))
        assertEquals("2 fields", quantity(Locale.ENGLISH, "profile_editor_fields", 2))
        assertEquals("1 个字段", quantity(Locale.SIMPLIFIED_CHINESE, "profile_editor_fields", 1))
        assertEquals("1 поле", quantity(Locale.forLanguageTag("ru"), "profile_editor_fields", 1))
        assertEquals("2 поля", quantity(Locale.forLanguageTag("ru"), "profile_editor_fields", 2))
        assertEquals("5 полей", quantity(Locale.forLanguageTag("ru"), "profile_editor_fields", 5))
    }

    @Test
    fun dnsCategoryTitleUsesStringReference() {
        val titleId = preferenceTitleResource("mihomo_dns_category")
        assertEquals(R.string.profile_section_dns, titleId)
        assertEquals("DNS", context.getString(titleId))
    }

    @Test
    fun bannerAuthorSummaryUsesStringReference() {
        val textId = layoutTextResource(R.layout.uwu_banner_theme, R.id.uwu_mikubox_author_summary)
        assertTrue("Author summary must be a string resource, was $textId", textId != 0)
        val expected = intArrayOf(72, 97, 116, 115, 117, 110, 101, 77, 105, 107, 117, 85, 119, 85)
            .map { it.toChar() }
            .joinToString("")
        assertEquals(expected, context.getString(textId))
    }

    @Test
    fun vlessEncryptionDefaultStaysProtocolValue() {
        assertEquals("none", layoutEditText("et_security"))
    }

    @Test
    fun visualConfigEditorBindsSingularEntryAndField() {
        val themed = ContextThemeWrapper(localized(Locale.ENGLISH), R.style.AppThemeBase)
        val editor = VisualConfigEditor(themed) {}
        editor.load(
            """
            proxies:
              - name: alpha
                type: ss
                server: example.com
            custom:
              only: true
            """.trimIndent(),
        )
        val texts = collectTexts(editor)
        assertTrue("Expected singular list summary, saw $texts", texts.contains("1 entry"))
        assertFalse("List summary must not stay plural for one item: $texts", texts.contains("1 entries"))
        assertTrue("Expected singular field summary, saw $texts", texts.contains("1 field"))
        assertFalse("Field summary must not stay plural for one field: $texts", texts.contains("1 fields"))
    }

    private fun localized(locale: Locale): Context {
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(config)
    }

    private fun quantity(locale: Locale, name: String, count: Int): String {
        val localized = localized(locale)
        val id = localized.resources.getIdentifier(name, "plurals", localized.packageName)
        assertTrue("$name must be a plurals resource in $locale", id != 0)
        return localized.resources.getQuantityString(id, count, count)
    }

    private fun preferenceTitleResource(key: String): Int {
        val parser = context.resources.getXml(R.xml.pref_core_settings)
        val androidNs = "http://schemas.android.com/apk/res/android"
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            if (parser.getAttributeValue(androidNs, "key") == key) {
                return parser.getAttributeResourceValue(androidNs, "title", 0)
            }
        }
        throw AssertionError("Missing preference key $key")
    }

    private fun layoutTextResource(layoutId: Int, viewId: Int): Int {
        val parser = context.resources.getLayout(layoutId)
        val androidNs = "http://schemas.android.com/apk/res/android"
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            val id = parser.getAttributeResourceValue(androidNs, "id", 0)
            if (id == viewId) return parser.getAttributeResourceValue(androidNs, "text", 0)
        }
        throw AssertionError("Missing view id $viewId")
    }

    private fun layoutEditText(idName: String): String {
        val parser = context.resources.getLayout(R.layout.activity_server_vless)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val viewId = context.resources.getIdentifier(idName, "id", context.packageName)
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            if (parser.getAttributeResourceValue(androidNs, "id", 0) == viewId) {
                return parser.getAttributeValue(androidNs, "text").orEmpty()
            }
        }
        throw AssertionError("Missing edit text $idName")
    }

    private fun collectTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(view: View) {
            if (view is TextView) view.text?.toString()?.let(out::add)
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
        }
        walk(root)
        return out
    }
}
