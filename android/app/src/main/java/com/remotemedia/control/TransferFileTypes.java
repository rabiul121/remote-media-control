package com.remotemedia.control;

import java.util.Locale;

final class TransferFileTypes {
    private TransferFileTypes() { }

    static String category(String name, String mime) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String extension = lower.contains(".") ? lower.substring(lower.lastIndexOf('.') + 1) : "";
        if (extension.matches("png|jpe?g|gif|webp|bmp|heic|heif|avif|tiff?|arw|cr2|dng|nef|orf|raw"))
            return "Photos";
        if (extension.matches("mp4|m4v|mkv|avi|mov|wmv|mpeg|mpg|webm|ts|3g2|3gp|flv|ogv|m2ts|m2v|m3u8"))
            return "Video";
        if (extension.matches("mp3|m4a|m4b|m4p|aac|ac3|amr|ape|flac|wav|ogg|oga|opus|wma|aiff?|mid|midi"))
            return "Audio";
        if (extension.matches("pdf|txt|md|rtf|docx?|xlsx?|pptx?|csv|odt|ods|odp|epub|json|xml|htm|html|key|numbers"))
            return "Documents";
        if (extension.matches("zip|rar|7z|tar|gz|bz2")) return "Archives";
        if (mime != null) {
            if (mime.startsWith("image/")) return "Photos";
            if (mime.startsWith("video/")) return "Video";
            if (mime.startsWith("audio/")) return "Audio";
            if (mime.startsWith("text/") || mime.contains("pdf") || mime.contains("document") ||
                    mime.contains("spreadsheet") || mime.contains("presentation")) return "Documents";
            if (mime.contains("zip") || mime.contains("compressed") || mime.contains("archive")) return "Archives";
        }
        return "Other";
    }
}
