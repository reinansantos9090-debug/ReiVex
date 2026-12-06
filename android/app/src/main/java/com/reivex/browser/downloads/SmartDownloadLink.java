package com.reivex.browser.downloads;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Conservative, offline classification for the opt-in clipboard suggestion. */
public final class SmartDownloadLink {
    private static final int MAX_LENGTH = 16384;
    private static final Set<String> EXTENSIONS = new HashSet<>(Arrays.asList(
        "zip", "7z", "rar", "tar", "gz", "apk", "xapk", "apks", "pdf", "epub",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "iso",
        "jpg", "jpeg", "png", "webp", "gif", "avif",
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "mpeg", "mpg", "3gp", "ts",
        "mp3", "aac", "m4a", "ogg", "opus", "flac", "wav", "m3u8", "mpd", "torrent"
    ));

    private SmartDownloadLink() {}

    public static String fromClipboard(CharSequence clipboard) {
        return fromClipboard(clipboard, false, "");
    }

    public static String fromClipboard(CharSequence clipboard, boolean anyLink, String excluded) {
        if (clipboard == null || clipboard.length() > MAX_LENGTH) return null;
        String text = clipboard.toString().trim();
        if (text.isEmpty()) return null;
        try {
            URI uri = new URI(text);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getPort() == 0 || uri.getPort() > 65535) return null;
            String path = uri.getPath();
            if (path == null || path.chars().anyMatch(Character::isISOControl)) return null;
            int dot = path.lastIndexOf('.');
            String extension = dot > path.lastIndexOf('/') && dot < path.length() - 1
                ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
            if (!extension.isEmpty()) {
                for (String blocked : excluded.toLowerCase(Locale.ROOT).split("[,;\\s]+")) {
                    if (extension.equals(blocked.startsWith(".") ? blocked.substring(1) : blocked)) return null;
                }
            }
            return anyLink || EXTENSIONS.contains(extension) ? text : null;
        } catch (URISyntaxException invalid) {
            return null;
        }
    }
}
