package com.mikubox.mihomo

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.miku.ray.AppConfig
import com.miku.ray.MikuProfiles
import com.miku.ray.R
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.dto.VmessQRCode
import com.miku.ray.dto.entities.AssetUrlItem
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.enums.NetworkType
import com.miku.ray.fmt.AnytlsFmt
import com.miku.ray.fmt.ShadowsocksFmt
import com.miku.ray.fmt.SocksFmt
import com.miku.ray.fmt.VlessFmt
import com.miku.ray.fmt.VmessFmt
import com.miku.ray.fmt.WireguardFmt
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.server.ConfigDocument
import com.miku.ray.ui.server.VisualConfigEditor
import com.miku.ray.ui.urlscheme.UrlSchemeActivity
import com.miku.ray.ui.userasset.UserAssetUrlActivity
import com.miku.ray.ui.userasset.UserAssetViewModel
import com.miku.ray.util.CustomFontManager
import com.miku.ray.util.FakeDnsIpPool
import com.miku.ray.util.HttpUtil
import com.miku.ray.util.ImportConfirmation
import com.miku.ray.util.InProcessLogBuffer
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.Utils
import com.mikubox.mihomo.core.ScriptLibrary
import com.mikubox.mihomo.core.parseProxyEndpoint
import com.mikubox.mihomo.profile.MihomoProfileImporter
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.service.FileImportActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.fakes.RoboMenuItem
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.URLEncoder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.round4_import_yaml_http"],
)
class Round4ImportYamlHttpTest {
    private lateinit var context: Application

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        InProcessLogBuffer.clear()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        InProcessLogBuffer.clear()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    // --- I-01 & I-02: UrlSchemeActivity ---

    @Test
    fun urlSchemeActionSendRequiresConfirmationAndDoesNotDoubleDecode() {
        val raw = "https://provider.example/sub?token=a+b&next=%2Fws%3Fa%3D1%26insecure%3D1"
        val profilesImplField = MikuProfiles::class.java.getDeclaredField("impl").apply { isAccessible = true }
        val previousProfilesImpl = profilesImplField.get(MikuProfiles)
        val imported = AtomicReference<String?>(null)
        MikuProfiles.install(object : MikuProfiles.Impl {
            override fun list(): List<MikuProfiles.Profile> = emptyList()
            override fun routingEnabled(id: String): Boolean = true
            override fun disabledPolicies(id: String): Set<String> = emptySet()
            override fun setRoutingEnabled(id: String, enabled: Boolean) = Unit
            override fun setPolicyEnabled(id: String, policy: String, enabled: Boolean) = Unit
            override fun groups(): List<MikuProfiles.Group> = emptyList()
            override fun createGroup(name: String): MikuProfiles.Group = MikuProfiles.Group("g", name)
            override fun deleteGroup(id: String) = Unit
            override fun moveToGroup(id: String, groupId: String) = Unit
            override fun get(id: String): MikuProfiles.Profile? = null
            override fun save(id: String?, name: String, content: String): String = id ?: "p"
            override fun saveShareLink(id: String?, name: String, shareLink: String, groupId: String?): String = id ?: "p"
            override fun importContent(content: String, groupId: String): Pair<Int, Int> {
                imported.set(content)
                return 1 to 0
            }
            override fun remove(id: String) = Unit
            override fun select(id: String) = Unit
            override fun sync() = Unit
            override fun exportBackup(): String = "{}"
            override fun validateBackup(content: String) = Unit
            override fun restoreBackup(content: String) = Unit
        })
        try {
            // 1. ACTION_SEND requires confirmation, then passes literal '+' and '%26' without double-decoding.
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, raw)
            }
            val sendController = Robolectric.buildActivity(UrlSchemeActivity::class.java, sendIntent).setup()
            try {
                val dialog = ShadowDialog.getLatestDialog()
                assertNotNull("ACTION_SEND must display ImportConfirmation dialog", dialog)
                assertTrue("ImportConfirmation dialog must be showing", dialog.isShowing)
                assertTrue(
                    "Confirmation must name source host",
                    collectTexts(dialog.window?.decorView).any { it.contains("https://provider.example") },
                )
                assertNull("No import may run before user accepts", imported.get())

                dialog.findViewById<Button>(android.R.id.button1).performClick()
                awaitImported(imported)
                assertEquals(raw, imported.get())
            } finally {
                sendController.pause().stop().destroy()
            }

            // 2. ACTION_VIEW with mixed-case INSTALL-CONFIG, '+', '%26', and trailing empty '#'
            // must preserve '+'/'%26' and must NOT append outer fragment (!prepared.contains('#')).
            ShadowDialog.reset()
            imported.set(null)
            val innerWithTrailingHash = "https://provider.example/sub?token=a+b&next=%26flag%3D1#"
            val trailingHashIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("clash://INSTALL-CONFIG?url=${URLEncoder.encode(innerWithTrailingHash, "UTF-8")}#outer-frag"),
            )
            val viewTrailingController = Robolectric.buildActivity(UrlSchemeActivity::class.java, trailingHashIntent).setup()
            try {
                val dialog = ShadowDialog.getLatestDialog()
                assertNotNull("ACTION_VIEW must display ImportConfirmation dialog", dialog)
                assertTrue(dialog.isShowing)
                assertTrue(collectTexts(dialog.window?.decorView).any { it.contains("https://provider.example") })
                assertNull("No import may run before user accepts", imported.get())

                dialog.findViewById<Button>(android.R.id.button1).performClick()
                awaitImported(imported)
                assertEquals(innerWithTrailingHash, imported.get())
            } finally {
                viewTrailingController.pause().stop().destroy()
            }

            // 3. ACTION_VIEW with mixed-case INSTALL-CONFIG and no '#' in inner URL appends outer fragment.
            ShadowDialog.reset()
            imported.set(null)
            val innerNoHash = "https://provider.example/sub?token=a+b&next=%26flag%3D1"
            val fragIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("clash://INSTALL-CONFIG?url=${URLEncoder.encode(innerNoHash, "UTF-8")}#frag"),
            )
            val viewFragController = Robolectric.buildActivity(UrlSchemeActivity::class.java, fragIntent).setup()
            try {
                val dialog = ShadowDialog.getLatestDialog()
                assertNotNull(dialog)
                dialog.findViewById<Button>(android.R.id.button1).performClick()
                awaitImported(imported)
                assertEquals("$innerNoHash#frag", imported.get())
            } finally {
                viewFragController.pause().stop().destroy()
            }
        } finally {
            profilesImplField.set(MikuProfiles, previousProfilesImpl)
        }
    }

    // --- I-03: ProxyEndpointFilter ---

    @Test
    fun proxyEndpointFilterTrimsTypeAndRejectsMalformedHostsOrPorts() {
        assertNull(parseProxyEndpoint("""{"address":"example.test:443","type":"  Hysteria2  "}"""))
        assertNull(parseProxyEndpoint("""{"address":"example.test:443","type":" hy2 "}"""))
        assertNull(parseProxyEndpoint("""{"address":"example.test:443","type":" tuic "}"""))
        assertNull(parseProxyEndpoint("""{"address":"example.test:443","type":" wireguard "}"""))
        assertNull(parseProxyEndpoint("""{"address":"[]:443","type":"VLESS"}"""))
        assertNull(parseProxyEndpoint("""{"address":"[   ]:443","type":"VLESS"}"""))
        assertNull(parseProxyEndpoint("""{"address":"   :443","type":"VLESS"}"""))
        assertNull(parseProxyEndpoint("""{"address":"2001:db8::443","type":"VLESS"}"""))
        assertNull(parseProxyEndpoint("""{"address":"[2001:db8::1:443","type":"VLESS"}"""))
        assertNull(parseProxyEndpoint("""{"address":"example.test:+443","type":"VLESS"}"""))
        assertNull(parseProxyEndpoint("""{"address":"example.test:0","type":"VLESS"}"""))
        assertNull(parseProxyEndpoint("""{"address":"example.test:65536","type":"VLESS"}"""))

        assertEquals(
            "example.test" to 443,
            parseProxyEndpoint("""{"address":" example.test:443 ","type":" VLESS "}"""),
        )
        assertEquals(
            "2001:db8::1" to 8443,
            parseProxyEndpoint("""{"address":"[2001:db8::1]:8443","type":"trojan"}"""),
        )
    }

    // --- I-04: ImportConfirmation ---

    @Test
    fun importConfirmationOmitsOpaqueHostsSanitizesBidiAndAlignsWrappers() {
        assertEquals("ss://…", ImportConfirmation.describe("ss://YWVzLTI1Ni1nY206c2VjcmV0QDEuMi4zLjQ6ODM4OA=="))
        assertEquals("vmess://…", ImportConfirmation.describe("vmess://YWJjZA=="))
        assertEquals("ssr://…", ImportConfirmation.describe("ssr://YWJjZA=="))
        assertEquals("ss://a.example", ImportConfirmation.describe("ss://YWVz:cHc@a.example:8388#n"))

        val bidiLink = "https://%E2%80%AEevil.example%0A/path"
        val shown = ImportConfirmation.describe(bidiLink)
        assertEquals("https://evil.example", shown)
        assertFalse(shown.contains('\u202E'))
        assertFalse(shown.contains('\n'))

        val encoded = URLEncoder.encode("https://sub.example.org/api?token=SECRET", "UTF-8")
        assertEquals("https://sub.example.org", ImportConfirmation.describe("CLASH://INSTALL-CONFIG?url=$encoded"))
        assertEquals("https://sub.example.org", ImportConfirmation.describe("SN://SUBSCRIPTION?url=$encoded"))
        assertEquals("https://sub.example.org", ImportConfirmation.describe("v2rayng://install-sub?url=$encoded"))
        assertEquals("clash://other", ImportConfirmation.describe("clash://other?url=$encoded"))
    }

    // --- I-05: MihomoProfileImporter ---

    @Test
    fun profileImporterRejectsInvalidSubscriptionSchemesWithoutPersistingShell() {
        assertThrows(Exception::class.java) {
            MihomoProfileImporter.importUri(context, Uri.parse("clash://install-config?url=file:///etc/passwd"))
        }
        assertThrows(Exception::class.java) {
            MihomoProfileImporter.importUri(context, Uri.parse("v2rayng://install-config?url=javascript:alert(1)"))
        }
        assertThrows(Exception::class.java) {
            MihomoProfileImporter.importSubscription(context, "Bad", "ftp://example.com/sub")
        }
        assertTrue(
            "Invalid subscription URLs must not persist shell profiles",
            MihomoProfileStore.profiles(context).isEmpty(),
        )
    }

    // --- I-06: Live fmt/*.toUri ---

    @Test
    fun liveFmtToUriPreservesCredentialsTransportsAndGuardsNulls() {
        val anytls = ProfileItem.create(EConfigType.ANYTLS).apply {
            remarks = "A"
            server = "example.com"
            serverPort = "443"
            password = "secret:password"
            alpn = "h2, h3"
        }
        val anytlsUri = AnytlsFmt.toUri(anytls)
        assertTrue(anytlsUri, anytlsUri.startsWith("secret%3Apassword@example.com:443?"))
        assertTrue(anytlsUri, anytlsUri.contains("alpn=h2%2Ch3"))
        assertFalse(anytlsUri, anytlsUri.contains("%2C%2C"))

        val ss = ProfileItem.create(EConfigType.SHADOWSOCKS).apply {
            remarks = "SS"
            server = "example.com"
            serverPort = "8388"
            method = "aes-256-gcm"
            password = null
            headerType = "http"
            host = "cdn.example"
            path = "/obfs"
        }
        val ssUri = ShadowsocksFmt.toUri(ss)
        val ssCreds = Utils.decode(Utils.decodeURIComponent(ssUri.substringBefore('@')))
        assertEquals("aes-256-gcm:", ssCreds)
        assertTrue(ssUri, ssUri.contains("plugin=obfs-local%3Bobfs%3Dhttp%3Bobfs-host%3Dcdn.example%3Bpath%3D%2Fobfs"))

        val socks = ProfileItem.create(EConfigType.SOCKS).apply {
            remarks = "S"
            server = "example.com"
            serverPort = "1080"
            username = ""
            password = "secret"
        }
        val socksCreds = Utils.decode(Utils.decodeURIComponent(SocksFmt.toUri(socks).substringBefore('@')))
        assertEquals(":secret", socksCreds)

        val vmessKcp = ProfileItem.create(EConfigType.VMESS).apply {
            remarks = "VK"
            server = "example.com"
            serverPort = "443"
            password = "uuid"
            network = NetworkType.KCP.type
            seed = "real-seed"
            path = "stale-path"
        }
        val kcpJson = JsonUtil.fromJson(Utils.decode(VmessFmt.toUri(vmessKcp)), VmessQRCode::class.java)!!
        assertEquals("real-seed", kcpJson.path)

        val vmessGrpc = ProfileItem.create(EConfigType.VMESS).apply {
            remarks = "VG"
            server = "example.com"
            serverPort = "443"
            password = "uuid"
            network = NetworkType.GRPC.type
            serviceName = "real-svc"
            authority = "real-auth"
            path = "stale-path"
            host = "stale-host"
        }
        val grpcJson = JsonUtil.fromJson(Utils.decode(VmessFmt.toUri(vmessGrpc)), VmessQRCode::class.java)!!
        assertEquals("real-svc", grpcJson.path)
        assertEquals("real-auth", grpcJson.host)

        val vlessH2 = ProfileItem.create(EConfigType.VLESS).apply {
            remarks = "H2"
            server = "example.com"
            serverPort = null
            password = "uuid"
            network = NetworkType.H2.type
        }
        val vlessUri = VlessFmt.toUri(vlessH2)
        assertFalse(vlessUri, vlessUri.contains(":null"))
        assertTrue(vlessUri, vlessUri.contains("type=h2"))

        val wg = ProfileItem.create(EConfigType.WIREGUARD).apply {
            remarks = "WG"
            server = "example.com"
            serverPort = "51820"
            secretKey = "priv"
            publicKey = "pub"
            localAddress = "10.0.0.2/32\t\n"
            reserved = "1, 2,\t3\n"
            preSharedKey = "psk\t "
        }
        val wgUri = WireguardFmt.toUri(wg)
        assertFalse(wgUri, wgUri.contains("%09"))
        assertFalse(wgUri, wgUri.contains("%0A"))
        assertTrue(wgUri, wgUri.contains("address=10.0.0.2%2F32"))
        assertTrue(wgUri, wgUri.contains("reserved=1%2C2%2C3"))
        assertTrue(wgUri, wgUri.contains("presharedkey=psk"))
    }

    // --- I-07: ScriptLibrary caps ---

    @Test
    fun scriptLibraryEnforcesCapsAndRejectsUntrimmedNames() {
        val tooManyScripts = JSONArray().apply {
            for (i in 0..ScriptLibrary.MAX_SCRIPTS) {
                put(JSONObject().put("id", "id-$i").put("name", "S$i").put("source", "x"))
            }
        }
        val tooManyDoc = JSONObject().put("version", 1).put("scripts", tooManyScripts).put("bindings", JSONObject())
        assertThrows(IllegalArgumentException::class.java) {
            ScriptLibrary.decode(tooManyDoc.toString())
        }

        val bigScripts = JSONArray().apply {
            for (i in 0 until 9) {
                put(JSONObject().put("id", "b-$i").put("name", "B$i").put("source", "a".repeat(256 * 1024)))
            }
        }
        val bigDoc = JSONObject().put("version", 1).put("scripts", bigScripts).put("bindings", JSONObject())
        assertThrows(IllegalArgumentException::class.java) {
            ScriptLibrary.decode(bigDoc.toString())
        }

        val untrimmedDoc = JSONObject()
            .put("version", 1)
            .put("scripts", JSONArray().put(JSONObject().put("id", "u1").put("name", " foo ").put("source", "x")))
            .put("bindings", JSONObject())
        assertThrows(IllegalArgumentException::class.java) {
            ScriptLibrary.decode(untrimmedDoc.toString())
        }

        val tooManyBindings = JSONObject().apply {
            for (i in 0..ScriptLibrary.MAX_BINDINGS) put("p-$i", ScriptLibrary.NONE)
        }
        val bindingsDoc = JSONObject().put("version", 1).put("scripts", JSONArray()).put("bindings", tooManyBindings)
        assertThrows(IllegalArgumentException::class.java) {
            ScriptLibrary.decode(bindingsDoc.toString())
        }
    }

    // --- I-10: FileImportActivity ---

    @Test
    fun fileImportActivityRejectsNonFileOrContentSchemesAndSanitizesClipData() {
        val bad = Robolectric.buildActivity(
            FileImportActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse("https://evil.example/a.mikubackup")),
        ).setup().get()
        assertTrue(bad.isFinishing)
        assertNull(Shadows.shadowOf(context).nextStartedActivity)

        val primary = Uri.parse("content://com.example.provider/backup.mikubackup")
        val extraSecret = Uri.parse("content://com.example.provider/secret.txt")
        val incoming = Intent(Intent.ACTION_VIEW, primary).apply {
            clipData = ClipData.newRawUri("primary", primary).apply {
                addItem(ClipData.Item(extraSecret))
            }
        }
        val good = Robolectric.buildActivity(FileImportActivity::class.java, incoming).setup().get()
        assertTrue(good.isFinishing)
        val outgoing = Shadows.shadowOf(context).nextStartedActivity
        assertNotNull(outgoing)
        assertEquals(1, outgoing.clipData?.itemCount)
        assertEquals(primary, outgoing.clipData?.getItemAt(0)?.uri)
    }

    // --- K-01, K-02, K-08, K-14: ConfigDocument & VisualConfigEditor ---

    @Test
    fun configDocumentRejectsCyclesDupStringifiedKeysMemoizesDagAndPreservesThreePartPolicy() {
        val cyclic = """
            mode: rule
            proxies:
              - &self
                name: loop
                next: *self
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) {
            ConfigDocument.parse(cyclic)
        }

        val dag = buildString {
            appendLine("a0: &a0 [x, y]")
            for (i in 1..20) {
                appendLine("a$i: &a$i [*a${i - 1}, *a${i - 1}]")
            }
        }
        val parsedDag = ConfigDocument.parse(dag)
        val top = parsedDag["a20"] as List<*>
        assertTrue("Memoized DAG must preserve shared identity", top[0] === top[1])

        val dupStringified = """
            dns:
              true: first
              "true": second
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) {
            ConfigDocument.parse(dupStringified)
        }

        assertEquals("src", ConfigDocument.policy("DOMAIN,example.com,src"))
        assertEquals("no-resolve", ConfigDocument.policy("DOMAIN,example.com,no-resolve"))
        assertEquals("PROXY", ConfigDocument.policy("IP-CIDR,1.1.1.1/32,PROXY,NO-RESOLVE,SRC"))
        assertEquals("DIRECT", ConfigDocument.policy("MATCH,DIRECT"))
    }

    @Test
    fun visualConfigEditorHandlesUppercaseFlagsInjectionAndBigInteger() {
        val themed = ContextThemeWrapper(context, R.style.AppThemeBase)
        var latestYaml = ""
        val editor = VisualConfigEditor(themed) { latestYaml = it }
        editor.load(
            """
            mode: rule
            huge: 123456789012345678901234567890
            rules:
              - IP-CIDR,1.1.1.1/32,PROXY,NO-RESOLVE,SRC
            """.trimIndent(),
        )

        // K-14: uppercase NO-RESOLVE and SRC flags preserved via real row navigation + clicks.
        val rulesLabel = themed.getString(R.string.profile_section_rules)
        findClickableByContentDescriptionPrefix(editor, "$rulesLabel,").performClick()
        findClickableByContentDescriptionPrefix(editor, "IP-CIDR,").performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val ruleDialog = ShadowDialog.getLatestDialog()
        ruleDialog.findViewById<Button>(android.R.id.button1).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            listOf("IP-CIDR,1.1.1.1/32,PROXY,no-resolve,src"),
            ConfigDocument.rules(ConfigDocument.parse(latestYaml)),
        )

        // Navigate back to root and exercise add-field dialog rejection of injected sibling YAML keys.
        findButtonByText(editor, rulesLabel).performClick()
        ShadowDialog.reset()
        findButtonByText(editor, themed.getString(R.string.profile_editor_add_field)).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val addDialog = ShadowDialog.getLatestDialog()
        val addInputs = collectEditTexts(addDialog.window?.decorView)
        addInputs[0].setText("extra")
        addInputs[1].setText("hello\ninjected: true")
        addDialog.findViewById<Button>(android.R.id.button1).performClick()
        assertNotNull("Injected sibling YAML key must set error", addInputs[1].error)
        assertTrue("Dialog must stay open on injection error", addDialog.isShowing)
        addDialog.dismiss()

        // K-14: BigInteger survives load(yaml) -> row click -> edit -> dump with exact precision.
        ShadowDialog.reset()
        findClickableByContentDescriptionPrefix(editor, "huge,").performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val editDialog = ShadowDialog.getLatestDialog()
        val hugeInput = collectEditTexts(editDialog.window?.decorView).single()
        assertEquals("123456789012345678901234567890", hugeInput.text.toString())
        hugeInput.setText("123456789012345678901234567899")
        editDialog.findViewById<Button>(android.R.id.button1).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Expected exact BigInteger in dumped YAML: $latestYaml", latestYaml.contains("123456789012345678901234567899"))
        assertEquals(BigInteger("123456789012345678901234567899"), ConfigDocument.parse(latestYaml)["huge"])
    }

    // --- K-03, K-06, K-15: HttpUtil ---

    @Test
    fun httpUtilStripsSensitiveHeadersOnCrossOriginRedirectRedactsLogsAndAllowsThreeRedirects() {
        var targetHwid: String? = null
        var targetAuth: String? = null
        var targetCookie: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.host) {
                    "origin.example" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://cdn.example/sub")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                    else -> {
                        targetHwid = req.header("X-HWID")
                        targetAuth = req.header("Authorization")
                        targetCookie = req.header("Cookie")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("ok".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
            }
            .build()

        val resp = HttpUtil.getUrlContentResponseWithUserAgent(
            UrlContentRequest(
                url = "https://origin.example/start",
                timeout = 5_000,
                hwid = "DEVICE-HWID-123",
                requestHeaders = """{"Authorization":"Bearer SECRET_TOKEN","Cookie":"sid=SECRET_COOKIE"}""",
            ),
            client,
        )
        assertEquals("ok", resp.content)
        assertNull("X-HWID must be stripped on cross-origin redirect", targetHwid)
        assertNull("Authorization must be stripped on cross-origin redirect", targetAuth)
        assertNull("Cookie must be stripped on cross-origin redirect", targetCookie)
        val logs = InProcessLogBuffer.getAllChronological().joinToString("\n")
        assertFalse("Secret Authorization header value leaked to logs", logs.contains("SECRET_TOKEN"))
        assertFalse("Secret Cookie header value leaked to logs", logs.contains("SECRET_COOKIE"))

        // toIdnUrl replaces only authority host, never userinfo, path, or query occurrences
        assertEquals(
            "https://xn--mnchen-3ya.de/path?ref=münchen.de",
            HttpUtil.toIdnUrl("https://münchen.de/path?ref=münchen.de"),
        )
        assertEquals(
            "https://münchen.de:pass@xn--mnchen-3ya.de/path?x=münchen.de",
            HttpUtil.toIdnUrl("https://münchen.de:pass@münchen.de/path?x=münchen.de"),
        )

        // maxRedirects = 3 allows exactly 3 redirects (4 total requests)
        val hop = AtomicInteger(0)
        val redirectClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val n = hop.getAndIncrement()
                if (n < 3) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://origin.example/hop${n + 1}")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("done".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()
        assertEquals(
            "done",
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = "https://origin.example/hop0", timeout = 5_000),
                redirectClient,
            ).content,
        )

        // 4th redirect fails with IOException("Too many redirects").
        val tooManyHop = AtomicInteger(0)
        val fourRedirectClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val n = tooManyHop.getAndIncrement()
                if (n < 4) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://origin.example/hop${n + 1}")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("unreachable".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()
        val tooManyError = assertThrows(IOException::class.java) {
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = "https://origin.example/hop0", timeout = 5_000),
                fourRedirectClient,
            )
        }
        assertEquals("Too many redirects", tooManyError.message)

        // HTTPS -> HTTP downgrade redirect is refused on both getUrlContentResponseWithUserAgent and getUrlContent.
        val plainHit = AtomicBoolean(false)
        val downgradeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().url.scheme == "http") {
                    plainHit.set(true)
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("leaked".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "http://plain.example/next")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()
        val downgradeErr = assertThrows(IOException::class.java) {
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = "https://secure.example/start", timeout = 5_000),
                downgradeClient,
            )
        }
        assertTrue(
            "Expected HTTPS-to-HTTP refusal message, got: ${downgradeErr.message}",
            downgradeErr.message.orEmpty().contains("https to http", ignoreCase = true),
        )
        assertFalse("HTTP downgrade target must never be requested", plainHit.get())

        InProcessLogBuffer.clear()
        assertNull(
            HttpUtil.getUrlContent(
                UrlContentRequest(url = "https://secure.example/start", timeout = 5_000, quiet = true),
                downgradeClient,
            ),
        )
        assertFalse("HTTP downgrade target must never be requested by getUrlContent", plainHit.get())
        val downgradeLogs = InProcessLogBuffer.getAllChronological().joinToString("\n")
        assertTrue(
            "Expected downgrade refusal in logs: $downgradeLogs",
            downgradeLogs.contains("Refusing insecure redirect from https to http"),
        )

        assertThrows(IOException::class.java) {
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = null, timeout = 5_000),
                redirectClient,
            )
        }
    }

    @Test
    fun httpUtilDownloadToFileIsAtomicBoundedRedactedAndBlocksDowngrade() {
        val dir = Files.createTempDirectory("round4-http-dl-").toFile()
        try {
            val target = File(dir, "asset.dat").apply { writeText("ORIGINAL_CONTENT") }

            // Mid-stream failure preserves original file and redacts query token
            val failingClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val body = object : okhttp3.ResponseBody() {
                        override fun contentType() = "application/octet-stream".toMediaType()
                        override fun contentLength() = -1L
                        override fun source(): BufferedSource = object : Source {
                            private var sent = false
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                if (!sent) {
                                    sent = true
                                    sink.writeUtf8("PARTIAL")
                                    return 7L
                                }
                                throw IOException("stream broken")
                            }
                            override fun timeout() = Timeout.NONE
                            override fun close() {}
                        }.buffer()
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body)
                        .build()
                }
                .build()

            assertFalse(
                HttpUtil.downloadToFile(
                    UrlContentRequest(url = "https://example.test/geo.dat?token=TOP_SECRET", timeout = 5_000),
                    target,
                    failingClient,
                ),
            )
            assertEquals("ORIGINAL_CONTENT", target.readText())
            assertEquals(
                "No temp files may remain after mid-stream failure",
                listOf("asset.dat"),
                dir.listFiles()?.map { it.name },
            )
            val logs = InProcessLogBuffer.getAllChronological().joinToString("\n")
            assertFalse("Query token leaked to logs: $logs", logs.contains("TOP_SECRET"))

            // Size cap rejects oversized stream and preserves original file
            val hugeClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("0123456789ABCDEF".toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }
                .build()
            assertFalse(
                HttpUtil.downloadToFile(
                    UrlContentRequest(url = "https://example.test/big.dat", timeout = 5_000),
                    target,
                    hugeClient,
                    maxBytes = 8L,
                ),
            )
            assertEquals("ORIGINAL_CONTENT", target.readText())
            assertEquals(
                "No temp files may remain after oversized download failure",
                listOf("asset.dat"),
                dir.listFiles()?.map { it.name },
            )

            // HTTPS -> HTTP downgrade redirect is refused
            val downgradeClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "http://plain.example/asset.dat")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                .build()
            assertFalse(
                HttpUtil.downloadToFile(
                    UrlContentRequest(url = "https://secure.example/asset.dat", timeout = 5_000),
                    target,
                    downgradeClient,
                ),
            )
            assertEquals("ORIGINAL_CONTENT", target.readText())
            assertEquals(
                "No temp files may remain after HTTPS-to-HTTP downgrade refusal",
                listOf("asset.dat"),
                dir.listFiles()?.map { it.name },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // --- K-11, K-15.5, Code #6/#7: UserAsset & CustomFontManager ---

    @Test
    fun userAssetRejectsRenameToBuiltInHiddenOrBidiNamesAndRejectsHtmlPayloads() {
        assertNull(UserAssetViewModel.sanitizeAssetFileName(".hidden"))
        assertNull(UserAssetViewModel.sanitizeAssetFileName("a\u202Etxt"))
        assertNull(UserAssetViewModel.sanitizeAssetFileName("a\nb.dat"))
        assertEquals("safe..rules.dat", UserAssetViewModel.sanitizeAssetFileName("safe..rules.dat"))

        val tmp = Files.createTempDirectory("round4-asset-").toFile()
        try {
            val emptyFile = File(tmp, "empty.dat").apply { writeBytes(ByteArray(0)) }
            val htmlFile = File(tmp, "html.dat").apply { writeText("  <!DOCTYPE html><html>captive</html>") }
            val validFile = File(tmp, "valid.dat").apply { writeBytes(byteArrayOf(0x0A, 0x05, 0x01, 0x02)) }
            assertFalse(UserAssetViewModel.isValidDownloadedAsset(emptyFile))
            assertFalse(UserAssetViewModel.isValidDownloadedAsset(htmlFile))
            assertTrue(UserAssetViewModel.isValidDownloadedAsset(validFile))

            val fakeFont = File(tmp, "fake.ttf").apply { writeText("<html>not a font</html>") }
            assertNull(CustomFontManager.restoreFontFile(context, fakeFont, "fake.ttf"))

            // restoreFontFile replaces regular font files while skipping '.' dotfiles.
            val fontDir = File(context.filesDir, "custom_font").apply {
                deleteRecursively()
                mkdirs()
            }
            val dotfile = File(fontDir, ".keep").apply { writeText("keep-me") }
            val realFontBytes = File("src/main/res/font/robotoregular.ttf").readBytes()
            val oldFont = File(fontDir, "old.otf").apply { writeBytes(realFontBytes) }
            val incomingFont = File(tmp, "restored.ttf").apply { writeBytes(realFontBytes) }
            try {
                val restored = CustomFontManager.restoreFontFile(context, incomingFont, "Restored.ttf")
                assertNotNull("Valid font must be restored", restored)
                assertEquals("font.ttf", restored!!.name)
                assertFalse("Previous non-dotfile font must be replaced", oldFont.exists())
                assertTrue("Dotfile must be skipped by restoreFontFile", dotfile.exists())
                assertEquals("keep-me", dotfile.readText())
            } finally {
                CustomFontManager.clearFont(context)
            }
        } finally {
            tmp.deleteRecursively()
        }

        MmkvManager.encodeAsset("custom-1", AssetUrlItem("custom.dat", "https://example.com/custom.dat"))
        val controller = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "custom-1"),
        ).setup()
        try {
            val activity = controller.get()
            activity.findViewById<EditText>(R.id.et_remarks).setText(AppConfig.GEOIP_DAT)
            assertTrue(activity.onOptionsItemSelected(RoboMenuItem(R.id.save_config)))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Renaming existing asset to built-in geo name must not finish activity", activity.isFinishing)
            assertEquals("custom.dat", MmkvManager.decodeAsset("custom-1")?.remarks)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // --- K-12 & K-13: JsonUtil, Utils, FakeDnsIpPool ---

    @Test
    fun jsonUtilPrettyPreservesNonIntegerAndOutOfRangeDoubles() {
        val json = JsonUtil.toJsonPretty(mapOf("ratio" to 1.75, "big" to 1e20, "neg" to -2.9, "whole" to 42.0))!!
        assertTrue(json, json.contains("1.75"))
        assertTrue(json, json.contains("-2.9"))
        assertFalse(json, json.contains("2147483647"))
        assertTrue(json, json.contains("\"whole\": 42"))
    }

    @Test
    fun utilsAndFakeDnsIpPoolEnforceStrictIpCidrPortAndCountryCode() {
        assertFalse(Utils.isIpAddress("1.2.3.4/999"))
        assertFalse(Utils.isIpAddress("1.2.3.4/33"))
        assertFalse(Utils.isIpAddress("1.2.3.4:notaport"))
        assertFalse(Utils.isIpAddress("1.2.3.4:99999"))
        assertFalse(Utils.isIpAddress("1.2.3.4:"))
        assertFalse(Utils.isIpAddress("1.2.3.4:+443"))
        assertFalse(Utils.isIpAddress("[::ffff:1.2.3.4"))
        assertFalse(Utils.isIpAddress("01.02.03.04"))
        assertFalse(Utils.isPureIpAddress("01.02.03.04"))
        assertTrue(Utils.isIpAddress("::FFFF:1.2.3.4"))
        assertTrue(Utils.isIpAddress("[::ffff:1.2.3.4]:443"))
        assertTrue(Utils.isPureIpAddress("::ffff:192.0.2.1"))
        assertTrue(Utils.isIpAddress("1.2.3.4/24"))
        assertTrue(Utils.isIpAddress("2001:db8::/64"))
        assertFalse(Utils.isIpAddress("2001:db8::/129"))
        assertEquals("", Utils.countryCodeToFlag("USA"))
        assertEquals("🇺🇸", Utils.countryCodeToFlag("us"))

        assertFalse(FakeDnsIpPool.isValid("01.02.03.04/24"))
        assertFalse(FakeDnsIpPool.isValid("+198.+18.0.0/+15"))
        assertFalse(FakeDnsIpPool.isValid("-0.-0.-0.-0/16"))
        assertFalse(FakeDnsIpPool.isValid("198.18.0.1/15"))
        assertTrue(FakeDnsIpPool.isValid("198.18.0.0/15"))
        assertTrue(FakeDnsIpPool.isValid("10.0.0.0/8"))
    }

    private fun awaitImported(imported: AtomicReference<String?>, timeoutMs: Long = 5_000L) {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadlineNanos) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (imported.get() != null) return
            LockSupport.parkNanos(5_000_000L)
        }
        throw AssertionError("Timed out waiting for UrlSchemeActivity import")
    }

    private fun findClickableByContentDescriptionPrefix(root: View, prefix: String): View {
        fun walk(v: View): View? {
            if (v.isClickable && v.contentDescription?.toString()?.startsWith(prefix) == true) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        return walk(root) ?: throw AssertionError("No clickable view with contentDescription starting with '$prefix'")
    }

    private fun findButtonByText(root: View, label: String): Button {
        fun walk(v: View): Button? {
            if (v is Button && v.text?.toString() == label) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        return walk(root) ?: throw AssertionError("No Button with text '$label'")
    }

    private fun collectTexts(root: View?): List<String> {
        root ?: return emptyList()
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView && !v.text.isNullOrBlank()) out += v.text.toString()
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    private fun collectEditTexts(root: View?): List<EditText> {
        root ?: return emptyList()
        val out = mutableListOf<EditText>()
        fun walk(v: View) {
            if (v is EditText) out += v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }
}
