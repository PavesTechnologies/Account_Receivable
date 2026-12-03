package com.AccountReceivableManagement.service_Imple.incoming_email;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validation of receipt and supporting-document files: only PDF, JPEG and PNG, decided by the file's content (magic
 * bytes) and required to agree with its extension - neither the extension nor the declared MIME type is trusted
 * alone. Also sanitizes client-supplied names and builds internal storage names. Stateless.
 */
public final class AttachmentInspector {

    public static final String PDF = "application/pdf";
    public static final String JPEG = "image/jpeg";
    public static final String PNG = "image/png";

    private static final Map<String, Set<String>> EXTENSIONS = Map.of(
            PDF, Set.of("pdf"),
            JPEG, Set.of("jpg", "jpeg"),
            PNG, Set.of("png"));

    private static final int MAX_NAME_LENGTH = 150;

    private AttachmentInspector() {
    }

    /** Outcome of validating one file. {@code contentType} is the detected type when accepted. */
    public record Verdict(boolean accepted, String contentType, String rejectionReason) {
        static Verdict accept(String type) {
            return new Verdict(true, type, null);
        }

        static Verdict reject(String reason) {
            return new Verdict(false, null, reason);
        }
    }

    public static Verdict inspect(String fileName, byte[] content, long maxBytes) {
        if (content == null || content.length == 0) {
            return Verdict.reject("Empty file.");
        }
        if (content.length > maxBytes) {
            return Verdict.reject("File exceeds the maximum size of " + maxBytes + " bytes.");
        }
        String detected = detect(content);
        if (detected == null) {
            return Verdict.reject("Unsupported file type: only PDF, JPG, JPEG and PNG are accepted.");
        }
        String extension = extension(fileName);
        if (extension == null || !EXTENSIONS.get(detected).contains(extension)) {
            return Verdict.reject("File extension does not match its content (" + detected + ").");
        }
        return Verdict.accept(detected);
    }

    /** Content type from magic bytes; {@code null} for anything else. */
    static String detect(byte[] c) {
        if (c.length >= 5 && c[0] == '%' && c[1] == 'P' && c[2] == 'D' && c[3] == 'F' && c[4] == '-') {
            return PDF;
        }
        if (c.length >= 8 && (c[0] & 0xFF) == 0x89 && c[1] == 'P' && c[2] == 'N' && c[3] == 'G'
                && c[4] == 0x0D && c[5] == 0x0A && c[6] == 0x1A && c[7] == 0x0A) {
            return PNG;
        }
        if (c.length >= 3 && (c[0] & 0xFF) == 0xFF && (c[1] & 0xFF) == 0xD8 && (c[2] & 0xFF) == 0xFF) {
            return JPEG;
        }
        return null;
    }

    static String extension(String fileName) {
        if (fileName == null) {
            return null;
        }
        String name = sanitize(fileName);
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? null : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Display name safe to store and return: path components removed (no traversal), only letters, digits, space,
     * dot, dash and underscore kept, no leading dots, bounded length.
     */
    public static String sanitize(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "attachment";
        }
        String base = fileName.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        String cleaned = base.replaceAll("[^A-Za-z0-9 ._-]", "_").replaceAll("^[. ]+", "").trim();
        if (cleaned.isEmpty()) {
            return "attachment";
        }
        return cleaned.length() <= MAX_NAME_LENGTH ? cleaned : cleaned.substring(cleaned.length() - MAX_NAME_LENGTH);
    }

    /** Internal name: random, never derived from client input except the validated extension. */
    public static String storedName(String contentType) {
        String ext = PDF.equals(contentType) ? "pdf" : PNG.equals(contentType) ? "png" : JPEG.equals(contentType) ? "jpg" : "bin";
        return java.util.UUID.randomUUID() + "." + ext;
    }

    public static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available.", ex);
        }
    }
}
