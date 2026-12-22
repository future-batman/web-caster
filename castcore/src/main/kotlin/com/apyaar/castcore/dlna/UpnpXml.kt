package com.apyaar.castcore.dlna

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/** Small helpers for reading the XML that TVs send. Input is untrusted. */
internal object Xml {
    private val DOCTYPE = Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)

    /** Parses XML, refusing DTDs and external entities where the parser allows it. Null if invalid. */
    fun parse(xml: String): Document? = try {
        // TVs never need a DOCTYPE. Refusing it stops "entity bomb" tricks, even on
        // Android where the parser ignores the safety switches below.
        if (DOCTYPE.containsMatchIn(xml)) throw IllegalArgumentException("DOCTYPE not allowed")
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        val safety = listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
        )
        for ((feature, value) in safety) {
            try {
                factory.setFeature(feature, value)
            } catch (e: Exception) {
                // Android's parser does not know these switches and does not load external data anyway.
            }
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    } catch (e: Exception) {
        null
    }

    fun localName(e: Element): String = (e.localName ?: e.tagName).substringAfter(':')

    /** All elements below [root], in document order. */
    fun all(root: Node): List<Element> {
        val list = when (root) {
            is Document -> root.getElementsByTagName("*")
            is Element -> root.getElementsByTagName("*")
            else -> return emptyList()
        }
        return (0 until list.length).mapNotNull { list.item(it) as? Element }
    }

    fun text(e: Element): String = e.textContent?.trim().orEmpty()

    /** Text of the first element called [name] (ignoring any namespace prefix) anywhere below [root]. */
    fun firstText(root: Node, name: String): String? =
        all(root).firstOrNull { localName(it) == name }?.let { text(it) }

    /** Text of a direct child called [name]. */
    fun childText(parent: Element, name: String): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localName(child) == name) return text(child)
        }
        return null
    }
}

/** Reads a TV's device description (the XML found at the SSDP LOCATION address). */
object DeviceDescriptionParser {
    private const val MAX_NAME_CHARS = 100

    private fun clean(s: String?): String? =
        s?.filterNot { it.isISOControl() }?.trim()?.take(MAX_NAME_CHARS)?.ifEmpty { null }

    /**
     * Returns the device, or null if it is not a TV we can control (no AVTransport service).
     * Control addresses must be on the same host that answered the search.
     */
    fun parse(xml: String, location: String): DlnaDevice? {
        val doc = Xml.parse(xml) ?: return null
        val elements = Xml.all(doc)

        val urlBase = elements.firstOrNull { Xml.localName(it) == "URLBase" }?.let { Xml.text(it) }
        val base = urlBase?.takeIf { UpnpUrl.isHttp(it) && UpnpUrl.sameHost(it, location) } ?: location

        var avTransport: UpnpService? = null
        var renderingControl: UpnpService? = null
        for (service in elements.filter { Xml.localName(it) == "service" }) {
            val type = Xml.childText(service, "serviceType") ?: continue
            val control = Xml.childText(service, "controlURL") ?: continue
            val url = UpnpUrl.resolve(base, control) ?: continue
            if (!UpnpUrl.sameHost(url, location)) continue
            when {
                type.contains(":service:AVTransport:") && avTransport == null ->
                    avTransport = UpnpService(type, url)
                type.contains(":service:RenderingControl:") && renderingControl == null ->
                    renderingControl = UpnpService(type, url)
            }
        }
        val av = avTransport ?: return null

        val friendly = clean(Xml.firstText(doc, "friendlyName"))
        val model = clean(Xml.firstText(doc, "modelName"))
        return DlnaDevice(
            id = clean(Xml.firstText(doc, "UDN")) ?: location,
            name = friendly ?: model ?: "Unknown TV",
            manufacturer = clean(Xml.firstText(doc, "manufacturer")),
            model = model,
            location = location,
            avTransport = av,
            renderingControl = renderingControl,
        )
    }
}

/** A short, safe-to-share description of what a device offers, for the "Check network" report. */
object DeviceSummary {
    fun of(xml: String): String {
        val doc = Xml.parse(xml) ?: return "description is not valid XML"
        val all = Xml.all(doc)
        fun last(type: String) = type.split(':').filter { it.isNotEmpty() }.let { parts ->
            if (parts.size >= 2 && parts.last().all { it.isDigit() }) parts[parts.size - 2] else parts.lastOrNull().orEmpty()
        }
        val name = Xml.firstText(doc, "friendlyName")?.filterNot { it.isISOControl() }?.take(60)
        val model = Xml.firstText(doc, "modelName")?.filterNot { it.isISOControl() }?.take(60)
        val devices = all.filter { Xml.localName(it) == "deviceType" }.map { last(Xml.text(it)) }.distinct().take(6)
        val services = all.filter { Xml.localName(it) == "serviceType" }.map { last(Xml.text(it)) }.distinct().take(12)
        return "name=${name ?: "?"}; model=${model ?: "?"}; devices=${devices.joinToString(",")}; services=${services.joinToString(",")}"
    }
}

object SoapParsers {
    fun value(body: String, tag: String): String? {
        val doc = Xml.parse(body) ?: return null
        return Xml.firstText(doc, tag)
    }

    /** The UPnP error code and text from a failed command's answer, if present. */
    fun upnpError(body: String): Pair<Int?, String?> {
        val doc = Xml.parse(body) ?: return null to null
        return Xml.firstText(doc, "errorCode")?.toIntOrNull() to Xml.firstText(doc, "errorDescription")
    }
}
