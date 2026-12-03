package com.AccountReceivableManagement.service_Imple.incoming_email;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class AttachmentInspectorTest {

    static final byte[] PDF = "%PDF-1.7\n%test".getBytes(StandardCharsets.ISO_8859_1);
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0};

    @Test
    void pdfJpegPng_withMatchingExtension_areAccepted() {
        assertThat(AttachmentInspector.inspect("receipt.pdf", PDF, 1024).contentType()).isEqualTo("application/pdf");
        assertThat(AttachmentInspector.inspect("receipt.PNG", PNG, 1024).contentType()).isEqualTo("image/png");
        assertThat(AttachmentInspector.inspect("receipt.jpeg", JPEG, 1024).contentType()).isEqualTo("image/jpeg");
        assertThat(AttachmentInspector.inspect("receipt.jpg", JPEG, 1024).accepted()).isTrue();
    }

    @Test
    void extensionIsNotTrusted_contentMustMatch() {
        AttachmentInspector.Verdict renamedExe = AttachmentInspector.inspect("receipt.pdf",
                "MZ\u0090\u0000executable".getBytes(StandardCharsets.ISO_8859_1), 1024);
        assertThat(renamedExe.accepted()).isFalse();
        assertThat(renamedExe.rejectionReason()).contains("Unsupported file type");

        AttachmentInspector.Verdict pngNamedPdf = AttachmentInspector.inspect("receipt.pdf", PNG, 1024);
        assertThat(pngNamedPdf.accepted()).isFalse();
        assertThat(pngNamedPdf.rejectionReason()).contains("does not match");
    }

    @Test
    void oversizedOrEmptyFiles_areRejected() {
        assertThat(AttachmentInspector.inspect("receipt.pdf", PDF, 5).rejectionReason()).contains("maximum size");
        assertThat(AttachmentInspector.inspect("receipt.pdf", new byte[0], 1024).accepted()).isFalse();
    }

    @Test
    void fileNames_areSanitized_noPathTraversal_andStoredNamesAreGenerated() {
        assertThat(AttachmentInspector.sanitize("../../etc/passwd")).isEqualTo("passwd");
        assertThat(AttachmentInspector.sanitize("C:\\Windows\\..\\evil<script>.pdf")).isEqualTo("evil_script_.pdf");
        assertThat(AttachmentInspector.sanitize("..hidden.pdf")).isEqualTo("hidden.pdf");
        assertThat(AttachmentInspector.sanitize(null)).isEqualTo("attachment");
        assertThat(AttachmentInspector.storedName("application/pdf")).matches("[0-9a-f-]{36}\\.pdf");
    }
}
