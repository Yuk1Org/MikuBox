package com.mikubox.mihomo

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.w3c.dom.Element

internal fun parseManifestActivity(file: File, name: String): Element? {
    assertTrue("Manifest file must exist: ${file.path}", file.isFile)
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    val doc = factory.newDocumentBuilder().parse(file)
    val activities = doc.getElementsByTagName("activity")
    for (i in 0 until activities.length) {
        val element = activities.item(i) as Element
        if (element.getAttributeNS("http://schemas.android.com/apk/res/android", "name") == name) {
            return element
        }
    }
    return null
}
