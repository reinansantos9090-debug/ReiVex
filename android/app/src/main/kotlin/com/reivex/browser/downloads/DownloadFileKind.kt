package com.reivex.browser.downloads

import java.util.Locale

/**
 * Distinguish general downloads from video streams. A browser page title is
 * not evidence that its APK/PDF/ZIP download contains a movie.
 *
 * Preserve explicit filenames first; never infer APK from ZIP magic alone
 * because APK, JAR, EPUB and Office documents are all ZIP-based.
 */
internal object DownloadFileKind {
    private val nonVideoExtensions=setOf(
        "apk","apks","apkm","xapk","aab","zip","7z","rar","tar","gz","bz2","xz","zst",
        "jar","war","epub","pdf","txt","csv","json","xml","html","htm","md","log",
        "doc","docx","xls","xlsx","ppt","pptx","odt","ods","odp",
        "exe","msi","dmg","deb","rpm","iso","torrent","db","sqlite","sql",
        "png","jpg","jpeg","gif","webp","bmp","svg","ico","heic","heif","avif","tif","tiff",
        "mp3","m4a","aac","wav","flac","ogg","opus","aiff","aif","wma","mid","midi",
        "rtf"
    )
    private val mimeExtension=mapOf(
        "application/vnd.android.package-archive" to "apk",
        "application/x-android-package" to "apk",
        "application/pdf" to "pdf",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/x-7z-compressed" to "7z",
        "application/x-rar-compressed" to "rar",
        "application/epub+zip" to "epub",
        "application/java-archive" to "jar",
        "image/png" to "png",
        "image/jpeg" to "jpg",
        "image/webp" to "webp",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "audio/aac" to "aac",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "audio/flac" to "flac",
        "audio/ogg" to "ogg",
        "audio/opus" to "opus",
        "audio/aiff" to "aiff",
        "audio/x-aiff" to "aiff",
        "audio/x-m4a" to "m4a",
        "image/gif" to "gif",
        "image/bmp" to "bmp",
        "image/tiff" to "tiff",
        "image/x-tiff" to "tiff",
        "image/svg+xml" to "svg",
        "image/x-icon" to "ico",
        "image/vnd.microsoft.icon" to "ico",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "image/avif" to "avif",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/rtf" to "rtf",
        "text/csv" to "csv",
        "application/x-rar" to "rar",
        "application/vnd.rar" to "rar",
        "application/gzip" to "gz",
        "application/x-gzip" to "gz",
        "application/x-bzip2" to "bz2",
        "application/x-xz" to "xz",
        "application/zstd" to "zst",
        "application/x-tar" to "tar",
        "application/x-iso9660-image" to "iso",
        "text/markdown" to "md",
        "text/plain" to "txt"
    )
    private val mediaManifestMime=setOf(
        "application/vnd.apple.mpegurl","application/x-mpegurl",
        "application/dash+xml","application/vnd.ms-sstr+xml"
    )
    fun extension(name:String):String =
        name.substringBefore('?').substringBefore('#').substringAfterLast('/',name)
            .substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun isOrdinaryFileName(name:String?):Boolean =
        !name.isNullOrBlank() && extension(name) in nonVideoExtensions

    fun ordinaryExtensionFromMime(mime:String?):String? =
        mimeExtension[mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)]

    fun isOrdinaryMime(mime:String?):Boolean {
        val type=mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if(type.isBlank() || type=="application/octet-stream" || type=="binary/octet-stream" ||
            type in mediaManifestMime) return false
        return type.startsWith("audio/") || type.startsWith("image/") ||
            type.startsWith("text/") ||
            type.startsWith("application/") && !type.startsWith("application/vnd.apple.mpegurl")
    }

    fun isVideoDownload(
        url:String, disposition:String?, mime:String?, capturedVideo:Boolean
    ):Boolean {
        val suppliedName=DownloadResourceIdentity.authoritativeName(disposition)
            ?: DownloadResourceIdentity.fromUrl(url)
        // Explicit APK/PDF/ZIP names or a non-video content-type always win
        // over a generic GitHub/site page title.
        if(isOrdinaryFileName(suppliedName) || isOrdinaryMime(mime)) return false
        val type=mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if(capturedVideo || type.startsWith("video/") || type in mediaManifestMime)
            return true
        return extension(suppliedName.orEmpty()) in DownloadContainerDetector.knownExtensions ||
            extension(suppliedName.orEmpty()) in setOf("m3u8","mpd")
    }

    enum class SignatureKind { IMAGE, AUDIO, DOCUMENT, ARCHIVE, AMBIGUOUS_CONTAINER }
    data class Signature(val extension: String?, val kind: SignatureKind)

    /**
     * Classify only bounded, unambiguous magic. ISO-BMFF, EBML and Ogg are
     * reported as ambiguous containers: their signatures cannot distinguish
     * audio/video or their specific subtype. ZIP's PK header identifies only
     * ZIP, never APK/APKS/APKM/XAPK or another ZIP-based format.
     */
    fun signature(header:ByteArray):Signature? {
        val data=if(header.size<=MAX_SIGNATURE_BYTES) header else header.copyOf(MAX_SIGNATURE_BYTES)
        fun starts(vararg bytes:Int)=data.size>=bytes.size && bytes.indices.all { (data[it].toInt() and 0xff) == bytes[it] }
        fun ascii(offset:Int,length:Int)=if(data.size>=offset+length)
            String(data,offset,length,Charsets.US_ASCII) else ""
        fun sig(extension:String,kind:SignatureKind)=Signature(extension,kind)
        when {
            starts(0x25,0x50,0x44,0x46,0x2d) -> return sig("pdf",SignatureKind.DOCUMENT)
            starts(0x50,0x4b) && data.size>=4 &&
                (starts(0x50,0x4b,0x03,0x04) || starts(0x50,0x4b,0x05,0x06) || starts(0x50,0x4b,0x07,0x08)) ->
                return sig("zip",SignatureKind.ARCHIVE)
            starts(0x37,0x7a,0xbc,0xaf,0x27,0x1c) -> return sig("7z",SignatureKind.ARCHIVE)
            starts(0x52,0x61,0x72,0x21,0x1a,0x07,0x00) ||
                starts(0x52,0x61,0x72,0x21,0x1a,0x07,0x01,0x00) -> return sig("rar",SignatureKind.ARCHIVE)
            starts(0x1f,0x8b,0x08) -> return sig("gz",SignatureKind.ARCHIVE)
            starts(0x42,0x5a,0x68) && data.size>=4 && data[3].toInt() in '1'.code..'9'.code ->
                return sig("bz2",SignatureKind.ARCHIVE)
            starts(0xfd,0x37,0x7a,0x58,0x5a,0x00) -> return sig("xz",SignatureKind.ARCHIVE)
            starts(0x28,0xb5,0x2f,0xfd) -> return sig("zst",SignatureKind.ARCHIVE)
            starts(0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a) -> return sig("png",SignatureKind.IMAGE)
            starts(0xff,0xd8,0xff) -> return sig("jpg",SignatureKind.IMAGE)
            starts(0x47,0x49,0x46,0x38,0x37,0x61) || starts(0x47,0x49,0x46,0x38,0x39,0x61) ->
                return sig("gif",SignatureKind.IMAGE)
            starts(0x42,0x4d) -> return sig("bmp",SignatureKind.IMAGE)
            starts(0x00,0x00,0x01,0x00) -> return sig("ico",SignatureKind.IMAGE)
            starts(0x49,0x49,0x2a,0x00) || starts(0x4d,0x4d,0x00,0x2a) -> return sig("tif",SignatureKind.IMAGE)
            data.size>=12 && ascii(0,4)=="RIFF" && ascii(8,4)=="WEBP" -> return sig("webp",SignatureKind.IMAGE)
            starts(0x66,0x4c,0x61,0x43) -> return sig("flac",SignatureKind.AUDIO)
            data.size>=12 && ascii(0,4)=="RIFF" && ascii(8,4)=="WAVE" -> return sig("wav",SignatureKind.AUDIO)
            data.size>=12 && ascii(0,4)=="FORM" && ascii(8,4) in setOf("AIFF","AIFC") ->
                return sig("aiff",SignatureKind.AUDIO)
            starts(0x49,0x44,0x33) && data.size>=10 && data[3].toInt() in 2..4 &&
                data[4].toInt()!=0xff && (6..9).all { (data[it].toInt() and 0x80)==0 } ->
                return sig("mp3",SignatureKind.AUDIO)
            // These container signatures do not prove a video or a subtype.
            starts(0x1a,0x45,0xdf,0xa3) || ascii(0,4)=="OggS" ||
                (data.size>=12 && ascii(4,4)=="ftyp") -> return Signature(null,SignatureKind.AMBIGUOUS_CONTAINER)
        }
        return null
    }

    /** Compatibility helper for callers that only need a specific extension. */
    fun signatureExtension(header:ByteArray):String? = signature(header)?.extension

    private const val MAX_SIGNATURE_BYTES=4096

    /**
     * Correct a non-video falsely named .mp4/.bin. The server's original
     * filename or a specific MIME can distinguish APK from ZIP; bytes alone
     * must never guess an APK from the common PK signature.
     */
    fun recoveredName(
        initial:String, responseName:String?, responseMime:String?, header:ByteArray
    ):String? {
        // A valid video signature always wins over contradictory server MIME
        // or filename hints. Never relabel a playable MP4 as an APK.
        if(DownloadContainerDetector.sniff(header)!=null) return null
        val nameExtension=extension(initial)
        val detected=signatureExtension(header)
        val declared=ordinaryExtensionFromMime(responseMime)
        val reliableServerName=responseName?.takeIf(::isOrdinaryFileName)
        val serverExtension=reliableServerName?.let(::extension)
        val realExtension=when {
            detected=="zip" && serverExtension in setOf("apk","apks","apkm","xapk","aab",
                "zip","jar","war","epub","docx","xlsx","pptx","odt","ods","odp") ->
                serverExtension
            detected=="zip" && declared in setOf("apk","zip","epub","jar") -> declared
            detected=="zip" -> "zip"
            detected!=null -> detected
            declared!=null -> declared
            else -> null
        } ?: return null

        if(nameExtension==realExtension ||
            nameExtension !in DownloadContainerDetector.knownExtensions+setOf("bin","m3u8","mpd"))
            return null
        if(serverExtension==realExtension && !reliableServerName.isNullOrBlank())
            return reliableServerName
        return DownloadContainerDetector.outputName(initial,realExtension)
    }
}
