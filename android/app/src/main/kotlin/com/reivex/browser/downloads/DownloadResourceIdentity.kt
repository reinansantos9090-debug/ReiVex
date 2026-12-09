package com.reivex.browser.downloads

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** HTTP and signed-URL download metadata, independent of network and UI. */
internal object DownloadResourceIdentity {
    private val technical=Regex("""(?i)^(?:index|master|playlist|manifest|stream|video|videoplayback|download|downloadfile|file|media|resource|output|blob|part|object|asset|attachment|artifact|binary|unknown|tmp)(?:[-_. ]*\d+)?$""")
    private val numericId=Regex("""^\d{3,}$""")
    private val hexId=Regex("""(?i)^[a-f0-9]{16,}$""")
    private val uuid=Regex("""(?i)^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$""")
    private val versionedFilename = Regex("""(?i)^[a-z][a-z0-9 ._-]{2,}[-_ .]v?\d+(?:\.\d+)+(?=[-_. ]|$)""")
    private val bidiControls=Regex("[\\u061c\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
    private val encodedBidi=Regex("(?i)%e2%80%(?:8e|8f|aa|ab|ac|ad|ae|af)|%e2%81%(?:a6|a7|a8|a9)|%ef%bb%bf")

    /** RFC 5987 uses path escaping; preserve literal '+' rather than turning it into a space. */
    private fun decodePercent(value:String,charset:String):String =
        URLDecoder.decode(value.replace("+","%2B"),charset)

    private fun decode(value:String,charset:String="UTF-8"):String =
        runCatching {decodePercent(value,charset)}.getOrDefault(value)
    private fun decodeQuery(value:String):String =
        runCatching {URLDecoder.decode(value,"UTF-8")}.getOrDefault(value)

    private fun clean(value:String):String {
        // Do not decode a second time: filename= is a literal token while
        // filename*= and URL components are decoded exactly at their parser.
        val cleaned=value.replace(encodedBidi,"")
            .replace(Regex("(?i)%(?:2e|2f|5c|00|0[1-9a-f]|1[0-9a-f]|7f)")," ")
            .trim().trim('"','\'').replace(bidiControls,"")
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]""")," ")
            .replace(Regex("""\s+""")," ").trim { it=='.' || it.isWhitespace() }
        if(cleaned.length<=195 && cleaned.toByteArray(Charsets.UTF_8).size<=240)return cleaned
        val ext=cleaned.substringAfterLast('.',"").takeIf { it.length in 1..16 && it.all(Char::isLetterOrDigit) }
        val stem=if(ext==null) cleaned else cleaned.substringBeforeLast('.')
        val allowance=240-(ext?.toByteArray(Charsets.UTF_8)?.size?.plus(1)?:0)
        val bounded=truncateUtf8(stem,allowance,195-(ext?.length?.plus(1)?:0)).trimEnd(' ','.')
        return if(ext==null) bounded else "$bounded.$ext"
    }

    private fun truncateUtf8(value:String,maxBytes:Int,maxUnits:Int):String {
        val out=StringBuilder()
        var offset=0
        var used=0
        while(offset<value.length) {
            val codePoint=value.codePointAt(offset)
            val chunk=String(Character.toChars(codePoint))
            val size=chunk.toByteArray(Charsets.UTF_8).size
            if(used+size>maxBytes || out.length+chunk.length>maxUnits)break
            out.append(chunk)
            used+=size
            offset+=Character.charCount(codePoint)
        }
        return out.toString()
    }

    fun disposition(header:String?):String? {
        if(header.isNullOrBlank())return null
        val extended=Regex("""(?i)(?:^|;)\s*filename\*\s*=\s*(?:"([^"]+)"|([^;]+))""")
            .find(header)?.let {it.groupValues[1].ifBlank {it.groupValues[2]}.trim()}
        if(extended!=null) {
            val charset=extended.substringBefore("'","").uppercase(Locale.ROOT)
            val encoded=extended.substringAfter("''",extended.substringAfterLast("'",""))
            if(charset in setOf("UTF-8","US-ASCII","ISO-8859-1") && encoded.isNotBlank()) {
                val candidate=runCatching {decodePercent(encoded,charset)}.getOrNull()?.let(::clean)
                if(!candidate.isNullOrBlank())return candidate
            }
        }
        val match=Regex("""(?i)(?:^|;)\s*filename\s*=\s*(?:"([^"]*)"|'([^']*)'|([^;]*))""")
            .find(header)?:return null
        return clean(match.groupValues.drop(1).firstOrNull(String::isNotBlank).orEmpty())
            .takeIf(String::isNotBlank)
    }

    fun opaque(value:String):Boolean {
        val name=value.substringAfterLast('/').substringBefore('?').trim()
        val stem=name.substringBeforeLast('.',name).lowercase(Locale.ROOT)
        // A long versioned package name is not a mixed-case storage token.
        if (DownloadFileKind.isOrdinaryFileName(name) && versionedFilename.containsMatchIn(stem)) return false
        return stem.isBlank() || technical.matches(stem) || numericId.matches(stem) || hexId.matches(stem) ||
            uuid.matches(stem) || stem.length>190 ||
            // CDN capability tokens are mixed-case IDs, sometimes with a v1. prefix.
            // Check the original case: lowercasing first hides this signal.
            name.substringBeforeLast('.',name).let { raw ->
                raw.length>=40 && !raw.any(Char::isWhitespace) &&
                    raw.any(Char::isUpperCase) && raw.any(Char::isLowerCase) &&
                    raw.any(Char::isDigit) &&
                    raw.all { it.isLetterOrDigit() || it in "-_.=" } &&
                    !Regex("""(?i)(?:s\d{1,2}e\d{1,3}|epis[oó]dio|episode|720p|1080p|2160p)""")
                        .containsMatchIn(raw)
            }
    }

    private fun params(url:String):Map<String,String> {
        val raw=runCatching {URI(url).rawQuery}.getOrNull()?:return emptyMap()
        return raw.split('&').take(80).mapNotNull {entry ->
            if(entry.isBlank())null else decodeQuery(entry.substringBefore('=')).lowercase(Locale.ROOT) to
                decodeQuery(entry.substringAfter('=',""))
        }.toMap()
    }

    fun fromUrl(url:String):String? {
        val query=params(url)
        val disposition=sequenceOf("response-content-disposition","response_content_disposition","content-disposition")
            .mapNotNull(query::get).firstOrNull()
        queryFilename(disposition)?.takeUnless(::opaque)?.let{return it}
        for(key in listOf("filename","file_name","download_name","downloadname")) {
            val candidate=clean(query[key].orEmpty())
            if(isUrlFileName(candidate))return candidate
        }
        return runCatching{URI(url).rawPath}.getOrNull()?.substringAfterLast('/')
            ?.let(::decode)?.let(::clean)?.takeIf(::isUrlFileName)
    }

    private fun isUrlFileName(name:String):Boolean =
        name.isNotBlank() && (!opaque(name) ||
            technical.matches(name.substringBeforeLast('.')) && hasConcreteExtension(name) &&
            (DownloadFileKind.isOrdinaryFileName(name) ||
                DownloadFileKind.extension(name) in DownloadContainerDetector.knownExtensions))

    private fun queryDispositionName(url:String):String? {
        val query=params(url)
        return sequenceOf("response-content-disposition","response_content_disposition","content-disposition")
            .mapNotNull(query::get).mapNotNull(::queryFilename).firstOrNull { !opaque(it) }
    }

    // Some object stores legacy-escape spaces inside this URL-only value.
    private fun queryFilename(value:String?):String? =
        disposition(value)?.replace("%20"," ")?.let(::clean)

    internal fun authoritativeName(header:String?):String? =
        disposition(header)?.takeUnless { opaque(it) && DownloadFileKind.extension(it) in setOf("bin", "tmp", "dat") }

    fun bestName(disposition:String?,url:String,contentType:String?):String? {
        val name=authoritativeName(disposition) ?: fromUrl(url)
        val declared=DownloadFileKind.ordinaryExtensionFromMime(contentType)
        if(name==null) return declared?.let { "download.$it" }
        val inferred = externalResponseExtension(contentType)
        val extension=DownloadFileKind.extension(name)
        val normalized=when {
            inferred==null -> name
            extension=="bin" && declared!=null -> name.substringBeforeLast('.')+"."+inferred
            !hasExplicitSuffix(name) -> "$name.$inferred"
            else -> name
        }
        return clean(normalized).takeIf(String::isNotBlank)
    }

    /** Specific server MIME only; wildcard/generic MIME cannot supply a suffix. */
    fun externalResponseExtension(contentType: String?): String? =
        DownloadFileKind.ordinaryExtensionFromMime(contentType) ?: when(contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
            "video/mp4" -> "mp4"
            "video/mp2t" -> "ts"
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-msvideo" -> "avi"
            "video/x-ms-wmv" -> "wmv"
            "video/x-flv" -> "flv"
            "video/3gpp" -> "3gp"
            "video/mpeg" -> "mpeg"
            else -> null
        }

    fun resolvedName(disposition: String?, resolvedUrl: String, originalUrl: String, contentType: String?): String? {
        val declared=authoritativeName(disposition)
        if(declared!=null) return bestName(disposition,resolvedUrl,contentType)
        val signedDisposition=queryDispositionName(resolvedUrl)
        if(signedDisposition!=null) return bestName(null,resolvedUrl,contentType)
        val resolved=bestName(null,resolvedUrl,contentType)
        val original=bestName(null,originalUrl,contentType)
        val originalHasConcreteName=fromUrl(originalUrl)?.let(::hasConcreteExtension)==true
        if(originalHasConcreteName) return original
        return resolved?.takeUnless(::opaque) ?: original ?: resolved
    }

    private fun hasExplicitSuffix(name:String):Boolean = DownloadFileKind.extension(name).let {
        it.length in 1..20 && it.any(Char::isLetter) && it.all(Char::isLetterOrDigit)
    }

    private fun hasConcreteExtension(name:String):Boolean {
        val ext=DownloadFileKind.extension(name)
        return hasExplicitSuffix(name) && ext!="bin" && ext !in setOf("m3u8","mpd","html","htm","php","aspx","asp","jsp","cgi","do")
    }

    fun contextualEpisodeName(url:String):String? {
        val path=runCatching{URI(url).rawPath}.getOrNull()?:return null
        val parts=path.split('/').filter(String::isNotBlank).map(::decode)
        if(parts.size<3)return null
        val position=parts.indices.reversed().firstOrNull {index ->
            val token=parts[index]
            token.matches(Regex("""(?i)(?:ep|episode|episodio|episódio)[-_ ]*0*\d{1,3}""")) ||
                (token.matches(Regex("""\d{1,3}""")) &&
                    parts.drop(index+1).any {it.endsWith(".m3u8",true)||it.endsWith(".mp4",true)})
        }?:return null
        val number=Regex("""\d{1,3}""").find(parts[position])?.value?:return null
        val slug=parts.take(position).asReversed().firstOrNull{p ->
            p.length in 4..90 && p.count(Char::isLetter)>=4 &&
                !opaque(p) && p.any {it in "-_ "} &&
                p.lowercase() !in setOf("streams","stream","video","animes","episodes","series","watch","media")
        }?:return null
        val title=slug.replace(Regex("""[-_]+""")," ").trim()
            .split(Regex("""\s+""")).joinToString(" ") {it.replaceFirstChar(Char::uppercaseChar)}.take(110)
        return clean(title+" - Episódio "+number.padStart(2,'0'))
    }
}
