package com.apyaar.castcore.dlna

import com.apyaar.castcore.detection.MediaType

/** The way we send HTTP requests; replaced by a fake in unit tests. */
interface HttpTransport {
    /** @throws java.io.IOException on network problems or an over-long answer */
    fun get(url: String, maxBytes: Int): HttpResult

    /** @throws java.io.IOException on network problems */
    fun post(url: String, headers: Map<String, String>, body: String): HttpResult
}

/**
 * Sends UPnP commands to one TV. Every method blocks, so call it from a
 * background thread. Failures are returned, never thrown.
 */
class UpnpClient(private val device: DlnaDevice, private val http: HttpTransport) {

    fun setUri(url: String, title: String?, type: MediaType): SoapResult = call(
        device.avTransport,
        "SetAVTransportURI",
        listOf(
            "InstanceID" to "0",
            "CurrentURI" to url,
            "CurrentURIMetaData" to Didl.build(url, title, type),
        ),
    )

    fun play(): SoapResult = call(device.avTransport, "Play", listOf("InstanceID" to "0", "Speed" to "1"))

    fun pause(): SoapResult = call(device.avTransport, "Pause", listOf("InstanceID" to "0"))

    fun stop(): SoapResult = call(device.avTransport, "Stop", listOf("InstanceID" to "0"))

    fun seek(positionMs: Long): SoapResult = call(
        device.avTransport,
        "Seek",
        listOf("InstanceID" to "0", "Unit" to "REL_TIME", "Target" to UpnpTime.format(positionMs)),
    )

    /** Null if the TV could not be asked. */
    fun transportState(): TransportState? {
        val r = call(device.avTransport, "GetTransportInfo", listOf("InstanceID" to "0"))
        if (!r.ok) return null
        return TransportState.parse(SoapParsers.value(r.body, "CurrentTransportState"))
    }

    /** Null if the TV could not be asked. Unknown values are reported as 0. */
    fun positionInfo(): PositionInfo? {
        val r = call(device.avTransport, "GetPositionInfo", listOf("InstanceID" to "0"))
        if (!r.ok) return null
        val position = UpnpTime.parse(SoapParsers.value(r.body, "RelTime")) ?: 0L
        val duration = UpnpTime.parse(SoapParsers.value(r.body, "TrackDuration")) ?: 0L
        return PositionInfo(position, duration)
    }

    /** Volume 0-100, or null if the TV has no volume control for us or could not be asked. */
    fun volume(): Int? {
        val service = device.renderingControl ?: return null
        val r = call(service, "GetVolume", listOf("InstanceID" to "0", "Channel" to "Master"))
        if (!r.ok) return null
        return SoapParsers.value(r.body, "CurrentVolume")?.toIntOrNull()?.coerceIn(0, 100)
    }

    fun setVolume(percent: Int): SoapResult {
        val service = device.renderingControl
            ?: return SoapResult(false, error = "This TV does not allow volume changes from the phone.")
        return call(
            service,
            "SetVolume",
            listOf("InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to percent.coerceIn(0, 100).toString()),
        )
    }

    private fun call(service: UpnpService, action: String, args: List<Pair<String, String>>): SoapResult {
        val headers = mapOf(
            "Content-Type" to "text/xml; charset=\"utf-8\"",
            "SOAPACTION" to Soap.actionHeader(service.serviceType, action),
        )
        val result = try {
            http.post(service.controlUrl, headers, Soap.envelope(service.serviceType, action, args))
        } catch (e: Exception) {
            return SoapResult(false, error = "Could not reach the TV. Check that it is on and on the same Wi-Fi.")
        }
        if (result.code in 200..299) return SoapResult(true, result.body)
        val (code, description) = SoapParsers.upnpError(result.body)
        return SoapResult(false, result.body, UpnpErrors.describe(code, description, result.code), code)
    }
}
