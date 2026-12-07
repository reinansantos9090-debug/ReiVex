package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadResourceIdentityTest {
    @Test fun signedCloudObjectProvidesFriendlyName() {
        val url="https://bucket.r2.cloudflarestorage.com/hub/8fe665d3e6f704da38443162bcd2a408" +
            "?X-Amz-Expires=28800&response-content-disposition=" +
            "attachment%3B%20filename%3D%22Hanaori-san.mp4%22"
        assertEquals("Hanaori-san.mp4",DownloadResourceIdentity.fromUrl(url))
        assertEquals("Hanaori-san.mp4",DownloadResourceIdentity.bestName(null,url,"application/octet-stream"))
        assertTrue(DownloadResourceIdentity.opaque("8fe665d3e6f704da38443162bcd2a408.bin"))
    }

    @Test fun contentDispositionExtendedUtf8WinsOverFallback() {
        assertEquals("Episódio 01.mp4",DownloadResourceIdentity.disposition(
            "attachment; filename=video.bin; filename*=UTF-8''Epis%C3%B3dio%2001.mp4"))
        assertEquals("A+B.mp4",DownloadResourceIdentity.disposition(
            "attachment; filename*=UTF-8''A%2BB.mp4"))
        assertEquals("Nome Final.mp4",DownloadResourceIdentity.disposition(
            "attachment; filename=\"Nome Final.mp4\""))
        assertEquals("literal%20token.apk",DownloadResourceIdentity.disposition(
            "attachment; filename=literal%20token.apk"))
    }

    @Test fun rejectsUnsafePathAndDoesNotPromoteOpaqueIds() {
        assertEquals("episode.mp4",DownloadResourceIdentity.disposition("attachment; filename=\"../episode.mp4\""))
        assertNull(DownloadResourceIdentity.fromUrl("https://cdn.example/resource/4af0f294e36b91c271e83430.mp4?sign=token"))
        assertNull(DownloadResourceIdentity.fromUrl("https://cdn.example/streams/master.m3u8"))
    }

    @Test fun pathOnlyInfersEpisodeWhenSeriesSlugAndNumberExplicit() {
        assertEquals("Solo Leveling Dublado - Episódio 01",
            DownloadResourceIdentity.contextualEpisodeName(
                "https://cdn.example/streams/s/solo-leveling-dublado/01/720p/index.m3u8"))
        assertNull(DownloadResourceIdentity.contextualEpisodeName("https://cdn.example/resource/0123456789abcdef.mp4"))
    }

    @Test fun contentTypeProvidesExtensionWithoutPretendingBinIsVideo() {
        assertEquals("Hanaori-san.mp4",DownloadResourceIdentity.bestName(
            null,"https://cdn.example/s/Hanaori-san","video/mp4"))
        assertEquals("Hanaori-san",DownloadResourceIdentity.bestName(
            null,"https://cdn.example/s/Hanaori-san","application/octet-stream"))
    }
    @Test fun rejectsMixedCaseCdnCapabilityWithoutRejectingEpisodeFile() {
        val token="v1.zW4qkAXt-NJKrGdCHKFzzfPFHquCg123K6aN6a9yNsAQdiftVMcDuJWCIAr.mp4"
        assertTrue(DownloadResourceIdentity.opaque(token))
        assertNull(DownloadResourceIdentity.bestName(null,"https://cdn.example/$token","video/mp4"))
        assertFalse(DownloadResourceIdentity.opaque(
            "Hanaori-san.Still.Wants.to.Fight.in.the.Next.Life.S01E01.720p.mp4"))
    }

    @Test fun originalConcreteExtensionOutranksCdnPathWithoutDisposition() {
        val cases=listOf(
            "https://downloads.example/releases/CloudBrowser-v2.7.1.apk" to "https://cdn.example/object/current.mp4",
            "https://downloads.example/manual.docx" to "https://cdn.example/object/current.bin",
        )
        for((original,final) in cases) {
            val expected=original.substringAfterLast('/')
            assertEquals(expected,DownloadResourceIdentity.resolvedName(
                "attachment; filename=download.bin",final,original,"application/octet-stream"))
        }
        val original="https://downloads.example/releases/CloudBrowser-v2.7.1.apk"
        val final="https://cdn.example/object/current"
        assertEquals("Right Name.apk",DownloadResourceIdentity.resolvedName(
            "attachment; filename*=UTF-8''Right%20Name.apk",final,original,"application/octet-stream"))
        assertEquals("Right Name.apk",DownloadResourceIdentity.resolvedName(null,
            "$final?response-content-disposition=attachment%3B%20filename%3DRight%2520Name.apk",
            original,"application/octet-stream"))
        assertEquals("Right Name.apk",DownloadResourceIdentity.resolvedName(null,
            "$final?response-content-disposition=attachment%3B+filename%3DRight+Name.apk",
            original,"application/octet-stream"))
    }

    @Test fun redirectedGenericMimeUsesValidFilenameEvidenceWhenExtendedEscapeIsInvalid() {
        val original = "https://files.example/Original.docx"
        val resolved = "https://cdn.example/object"
        val mime = "application/octet-stream"
        val malformed = "filename*=UTF-8''Manual%ZZ.bin"

        assertEquals("Manual.pdf", DownloadResourceIdentity.resolvedName(
            "attachment; filename=Manual.pdf; $malformed", resolved, original, mime))
        assertEquals("Original.docx", DownloadResourceIdentity.resolvedName(
            "attachment; $malformed", resolved, original, mime))
        assertEquals("Manual+Final.epub", DownloadResourceIdentity.resolvedName(
            "attachment; filename=Manual.pdf; filename*=UTF-8''Manual+Final.epub",
            resolved, original, mime))
    }

    @Test fun sanitizesEncodedSeparatorsBidiAndKeepsExtensionWhenLong() {
        val unsafe="..%252f..%252fsecret%25E2%2580%25AEgpj.exe"
        val cleaned=DownloadResourceIdentity.disposition(
            "attachment; filename*=UTF-8''$unsafe")!!
        assertFalse(cleaned.contains('/'))
        assertFalse(cleaned.contains('\\'))
        assertFalse(cleaned.any { it.code in setOf(0x202e,0x202d,0x200e,0x200f) })

        val long="A".repeat(240)+".apk"
        val bounded=DownloadResourceIdentity.bestName(
            "attachment; filename=\"$long\"","https://cdn.example/object", "application/octet-stream")!!
        assertTrue(bounded.toByteArray(Charsets.UTF_8).size<=240)
        assertTrue(bounded.length<=195)
        assertTrue(bounded.endsWith(".apk"))
    }

    @Test fun explicitNamesSurviveGenericOrIncorrectMime() {
        val url="https://cdn.example/object"
        assertEquals("file.jpg",DownloadResourceIdentity.resolvedName(
            null,url,"https://files.example/file.jpg","application/octet-stream"))
        assertEquals("picture.raw",DownloadResourceIdentity.bestName(
            "attachment; filename=picture.raw",url,"image/jpeg"))
        assertEquals("video.avi",DownloadResourceIdentity.resolvedName(
            "attachment; filename=video.avi",url,"https://files.example/other.webm","video/mp4"))
        assertEquals("1000.jpg",DownloadResourceIdentity.resolvedName(
            "attachment; filename=1000.jpg",url,"https://files.example/other.jpg","image/jpeg"))
    }

    @Test fun mimeSpecificTypesProvideOnlyTheirDeclaredExtension() {
        assertEquals("download.epub",DownloadResourceIdentity.bestName(null,
            "https://cdn.example/object","application/epub+zip"))
        assertEquals("download.webp",DownloadResourceIdentity.bestName(null,
            "https://cdn.example/object","image/webp"))
        assertEquals("download.7z",DownloadResourceIdentity.bestName(null,
            "https://cdn.example/object","application/x-7z-compressed"))
        assertNull(DownloadResourceIdentity.bestName(null,
            "https://cdn.example/object","application/octet-stream"))
    }
}
