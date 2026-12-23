package com.mikubox.mihomo

import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.MikuProfiles
import com.miku.ray.dto.entities.MikuRayExportPayload
import com.miku.ray.dto.entities.MikuRayExportedProfile
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MikuRayGroupFileManager
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.MikuRayFileCrypto
import com.miku.ray.ui.server.ConfigDocument
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.core.MikuRayProfiles
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.ProfileGroups
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.mikuray_native_profile_roundtrip"],
)
class MikuRayNativeProfileRoundTripTest {
    private lateinit var context: Context
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousBridgeContext: Context? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        previousProfilesImpl = readField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousBridgeContext = readField(MikuRayBridgeContext, "application") as Context?
        UiFeedbackShadowMmkv.reset()
        clearStores()
        MikuRayBridgeContext.attach(context)
        MikuProfiles.install(MikuRayProfiles)
    }

    @After
    fun tearDown() {
        writeField(MikuProfiles, "impl", previousProfilesImpl)
        writeField(MikuRayBridgeContext, "application", previousBridgeContext)
        UiFeedbackShadowMmkv.reset()
        clearStores()
    }

    @Test
    fun importCreatesCanonicalProfileAndSurvivesResync() {
        val config = """
            mixed-port: 7890
            mode: rule
            proxies:
              - name: "HK, Edge"
                type: vmess
                server: edge.example.com
                port: 443
                uuid: audit-uuid
                alterId: 0
                cipher: auto
                tls: true
                network: ws
                ws-opts:
                  path: /ws
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val payload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_PROFILE,
            name = "Imported profile",
            profiles = listOf(
                MikuRayExportedProfile(
                    profile = ProfileItem(configType = EConfigType.CUSTOM, remarks = "Imported profile"),
                    raw = config,
                ),
            ),
        )

        val imported = MikuRayGroupFileManager.importPayload(payload, "")

        assertEquals(1, imported)
        val stored = MihomoProfileStore.profiles(context).single()
        assertEquals("Imported profile", stored.name)
        assertEquals(config, stored.config)

        MikuRayProfileSync.sync(context)
        assertEquals(listOf(stored.id), MihomoProfileStore.profiles(context).map { it.id })
        assertEquals(config, MmkvManager.decodeServerRaw(stored.id))
    }

    @Test
    fun singleNodeExportEncryptRoundTripPreservesFullConfig() {
        val config = """
            mixed-port: 7890
            dns:
              enable: true
              nameserver:
                - https://1.1.1.1/dns-query
            proxies:
              - name: "Single Node"
                type: vmess
                server: single.example.com
                port: 443
                uuid: single-uuid
                alterId: 0
                cipher: auto
                tls: true
                network: ws
                ws-opts:
                  path: /single
            rules:
              - DOMAIN-SUFFIX,example.com,DIRECT
              - MATCH,DIRECT
        """.trimIndent()
        val original = MihomoProfileStore.create(context, "Single profile", config)

        val payload = MikuRayGroupFileManager.buildProfileExportPayload(original.id)
        assertNotNull(payload)
        assertEquals(config, payload!!.profiles.single().raw)

        val file = MikuRayGroupFileManager.encryptPayloadToFile(context, payload, "audit-pass", "single-profile")
        val decrypted = MikuRayGroupFileManager.decryptPayloadFromFile(file.readBytes(), "audit-pass")
        assertEquals(config, decrypted.profiles.single().raw)
        try {
            MikuRayGroupFileManager.decryptPayloadFromFile(file.readBytes(), "wrong-pass")
            throw AssertionError("Wrong password must fail")
        } catch (_: MikuRayFileCrypto.MikuRayCryptoException) {
        }

        clearStores()
        assertEquals(1, MikuRayGroupFileManager.importPayload(decrypted, ""))
        val imported = MihomoProfileStore.profiles(context).single()
        assertEquals("Single profile", imported.name)
        assertEquals(config, imported.config)

        MikuRayProfileSync.sync(context)
        assertEquals(listOf(imported.id), MihomoProfileStore.profiles(context).map { it.id })
    }

    @Test
    fun groupExportImportRoundTripsCanonicalMembershipAndConfigs() {
        val group = ProfileGroups.create(context, "Audit Group")
        val firstConfig = "proxies:\n  - {name: First, type: trojan, server: first.example.com, port: 443, password: first-pass}\nrules:\n  - MATCH,DIRECT"
        val secondConfig = "proxies:\n  - {name: Second, type: trojan, server: second.example.com, port: 443, password: second-pass}\nrules:\n  - MATCH,DIRECT"
        val first = MihomoProfileStore.create(context, "First", firstConfig, group.id)
        val second = MihomoProfileStore.create(context, "Second", secondConfig, group.id)
        MihomoProfileStore.create(context, "Outside", "rules:\n  - MATCH,DIRECT")

        val payload = MikuRayGroupFileManager.buildGroupExportPayload(group.id, "Audit Group")
        assertNotNull(payload)
        assertEquals(2, payload!!.profiles.size)
        assertEquals(setOf(firstConfig, secondConfig), payload.profiles.map { it.raw }.toSet())

        clearStores()
        assertEquals(2, MikuRayGroupFileManager.importPayload(payload, ""))

        val importedGroup = ProfileGroups.list(context).single { it.name == "Audit Group" }
        assertTrue(importedGroup.id != AppConfig.DEFAULT_SUBSCRIPTION_ID)
        val imported = MihomoProfileStore.profiles(context)
        assertEquals(2, imported.size)
        assertTrue(imported.all { it.groupId == importedGroup.id })
        assertEquals(setOf(firstConfig, secondConfig), imported.map { it.config }.toSet())

        MikuRayProfileSync.sync(context)
        assertEquals(
            setOf(importedGroup.id),
            MihomoProfileStore.profiles(context).map { it.groupId }.toSet(),
        )
        assertTrue(ProfileGroups.list(context).any { it.id == importedGroup.id && it.name == "Audit Group" })
    }

    @Test
    fun legacyRawlessProfilePayloadImportsIntoCanonicalStore() {
        val legacy = ProfileItem(
            configType = EConfigType.VMESS,
            remarks = "Legacy VMess",
            server = "legacy.example.com",
            serverPort = "443",
            password = "legacy-uuid",
            method = "auto",
            network = "ws",
            host = "cdn.example.com",
            path = "/legacy",
            security = "tls",
            sni = "cdn.example.com",
            insecure = true,
        )
        val payload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_PROFILE,
            name = "Legacy VMess",
            profiles = listOf(MikuRayExportedProfile(profile = legacy, raw = null)),
        )

        assertEquals(1, MikuRayGroupFileManager.importPayload(payload, ""))

        val imported = MihomoProfileStore.profiles(context).single()
        assertEquals("Legacy VMess", imported.name)
        val proxies = ConfigDocument.parse(imported.config)["proxies"] as List<*>
        val proxy = proxies.single() as Map<*, *>
        assertEquals("vmess", proxy["type"])
        assertEquals("legacy.example.com", proxy["server"])
        assertEquals("legacy-uuid", proxy["uuid"])
        assertEquals("cdn.example.com", proxy["servername"])

        MikuRayProfileSync.sync(context)
        assertEquals(listOf(imported.id), MihomoProfileStore.profiles(context).map { it.id })
    }

    @Test
    fun legacyHysteriaProfileConvertsUsingHysteria1Syntax() {
        val legacy = ProfileItem(
            configType = EConfigType.HYSTERIA,
            remarks = "Legacy Hysteria",
            server = "hy1.example.com",
            serverPort = "8443",
            password = "hy1-secret",
            obfsPassword = "hy1-obfs",
            sni = "hy1.example.com",
            bandwidthUp = "20 Mbps",
            bandwidthDown = "80 Mbps",
        )
        val payload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_PROFILE,
            name = "Legacy Hysteria",
            profiles = listOf(MikuRayExportedProfile(profile = legacy, raw = null)),
        )

        assertEquals(1, MikuRayGroupFileManager.importPayload(payload, ""))

        val imported = MihomoProfileStore.profiles(context).single()
        val proxies = ConfigDocument.parse(imported.config)["proxies"] as List<*>
        val proxy = proxies.single() as Map<*, *>
        assertEquals("hysteria", proxy["type"])
        assertEquals("hy1.example.com", proxy["server"])
        assertEquals(8443, (proxy["port"] as Number).toInt())
        assertEquals("hy1-secret", proxy["auth-str"])
        assertEquals("hy1-obfs", proxy["obfs"])
        assertEquals(null, proxy["obfs-protocol"])
        assertEquals("20 Mbps", proxy["up"])
        assertEquals("80 Mbps", proxy["down"])
        assertEquals("hy1.example.com", proxy["sni"])
    }

    @Test
    fun legacyRawlessPolicyGroupAndProxyChainImportAreRejectedWithoutPartialState() {
        val profiles = listOf(
            ProfileItem(configType = EConfigType.POLICYGROUP, remarks = "Legacy Policy"),
            ProfileItem(configType = EConfigType.PROXYCHAIN, remarks = "Legacy Chain"),
        )
        val groupPayload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_GROUP,
            name = "Legacy composites",
            profiles = profiles.map { MikuRayExportedProfile(profile = it, raw = null) },
        )
        val singlePayload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_PROFILE,
            name = "Legacy Policy",
            profiles = listOf(MikuRayExportedProfile(profile = profiles.first(), raw = null)),
        )

        listOf(groupPayload, singlePayload).forEach { payload ->
            val error = runCatching { MikuRayGroupFileManager.importPayload(payload, "") }.exceptionOrNull()
            assertNotNull("Unsupported legacy composites must fail explicitly", error)
            assertTrue(error!!.message.orEmpty().contains("cannot be imported"))
            assertTrue(MihomoProfileStore.profiles(context).isEmpty())
            assertTrue(ProfileGroups.list(context).none { it.name == "Legacy composites" })
        }
    }

    @Test
    fun failedGroupMemberImportRollsBackCreatedGroupAndEarlierMembers() {
        val payload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_GROUP,
            name = "Rollback Group",
            profiles = listOf(
                MikuRayExportedProfile(
                    profile = ProfileItem(configType = EConfigType.CUSTOM, remarks = "Valid"),
                    raw = "rules:\n  - MATCH,DIRECT",
                ),
                MikuRayExportedProfile(
                    profile = ProfileItem(configType = EConfigType.CUSTOM, remarks = "Invalid"),
                    raw = "rules: [unterminated",
                ),
            ),
        )

        assertEquals(0, MikuRayGroupFileManager.importPayload(payload, ""))

        assertTrue(MihomoProfileStore.profiles(context).isEmpty())
        assertTrue(ProfileGroups.list(context).none { it.name == "Rollback Group" })
    }

    private fun clearStores() {
        listOf(
            "mihomo_profiles",
            "mihomo_routing_choices",
            "mihomo_traffic",
            "miku_core_overrides",
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                return cls.getDeclaredField(name).apply { isAccessible = true }.get(target)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException("Field '$name' not found on ${target.javaClass.name}")
    }

    private fun writeField(target: Any, name: String, value: Any?) {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                cls.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException("Field '$name' not found on ${target.javaClass.name}")
    }
}
