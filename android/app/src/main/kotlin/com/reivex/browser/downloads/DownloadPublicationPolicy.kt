package com.reivex.browser.downloads

/** A direct file is not a request to convert its container or transcode the downloaded bytes. */
internal object DownloadPublicationPolicy {
    fun managedVideo(playerCapture: Boolean, hls: Boolean, dash: Boolean): Boolean =
        playerCapture || hls || dash

    fun shouldRemux(
        managedVideo: Boolean, sourceExtension: String, convertTs: Boolean,
        adaptiveStream: Boolean = false, outputExtension: String = "mp4",
    ): Boolean {
        if (!managedVideo || sourceExtension == outputExtension) return false
        if (sourceExtension in setOf("ts", "m2ts") && !convertTs) return false
        return sourceExtension in DownloadContainerDetector.convertibleExtensions ||
            adaptiveStream && sourceExtension in setOf("mp4", "m4v")
    }

    fun assembledAdaptiveCanBeSaved(
        recordedFormat:String, requestedFormat:String, savedBytes:Long, rowBytes:Long, total:Long,
    ):Boolean = savedBytes>0L && savedBytes==rowBytes && savedBytes==total &&
        recordedFormat==requestedFormat && requestedFormat in setOf("MP4","MKV")

    fun canInferNewName(automaticName: Boolean, name: String): Boolean =
        automaticName && DownloadFileKind.extension(name) in setOf("", "bin", "download", "dat")

    fun namedHtmlAttachment(disposition: String?): Boolean {
        if (!disposition.orEmpty().substringBefore(';').trim().equals("attachment", true)) return false
        val name = DownloadResourceIdentity.disposition(disposition) ?: return false
        return DownloadFileKind.extension(name) in setOf("html", "htm")
    }
}
