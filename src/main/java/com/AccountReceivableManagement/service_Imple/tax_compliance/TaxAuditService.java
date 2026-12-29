package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.tax_compliance.TaxAuditEvent;
import com.AccountReceivableManagement.entity.tax_compliance.TaxDocument;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.tax_compliance.TaxAuditEventRepository;
import com.AccountReceivableManagement.repo.tax_compliance.TaxDocumentRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.service_Imple.incoming_email.AttachmentInspector;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Append-only audit trail and evidence documents shared by every tax compliance record. */
@Service
@RequiredArgsConstructor
public class TaxAuditService {

    private final TaxAuditEventRepository eventRepository;
    private final TaxDocumentRepository documentRepository;
    private final ImapProperties imapProperties;

    public void record(TaxRecordType type, UUID recordId, String action, String from, String to, String note,
                       Actor actor) {
        eventRepository.save(TaxAuditEvent.builder()
                .recordType(type)
                .recordId(recordId)
                .action(action)
                .fromState(from)
                .toState(to)
                .note(note == null ? null : note.length() > 2000 ? note.substring(0, 2000) : note)
                .actorUserId(actor.userId())
                .actorName(actor.label())
                .build());
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.AuditEventView> history(TaxRecordType type, UUID recordId) {
        return eventRepository.findByRecordTypeAndRecordIdOrderByOccurredAtAsc(type, recordId).stream()
                .map(e -> new TaxComplianceDtos.AuditEventView(e.getAction(), e.getFromState(), e.getToState(),
                        e.getNote(), e.getActorName(), e.getOccurredAt()))
                .toList();
    }

    /** Stores an evidence file (PDF / JPEG / PNG, same inspection as payment documents). */
    public TaxDocument store(TaxRecordType type, UUID recordId, MultipartFile file, Actor actor) {
        if (file == null || file.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("Select a file to upload.");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            throw new GlobalExceptionHandler.ValidationException("The file could not be read.");
        }
        String name = AttachmentInspector.sanitize(file.getOriginalFilename());
        AttachmentInspector.Verdict verdict = AttachmentInspector.inspect(name, content, imapProperties.getMaxAttachmentBytes());
        if (!verdict.accepted()) {
            throw new GlobalExceptionHandler.ValidationException(verdict.rejectionReason());
        }
        return storeBytes(type, recordId, name, verdict.contentType(), content, actor);
    }

    /** Stores already-validated content (e.g. an imported 26AS CSV). */
    public TaxDocument storeBytes(TaxRecordType type, UUID recordId, String name, String contentType, byte[] content,
                                  Actor actor) {
        TaxDocument saved = documentRepository.save(TaxDocument.builder()
                .recordType(type)
                .recordId(recordId)
                .originalFileName(name)
                .contentType(contentType)
                .sizeBytes((long) content.length)
                .checksumSha256(AttachmentInspector.sha256(content))
                .content(content)
                .uploadedBy(actor.label())
                .uploadedByUserId(actor.userId())
                .build());
        record(type, recordId, "DOCUMENT_ADDED", null, null, "Document " + name, actor);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.DocumentView> documents(TaxRecordType type, UUID recordId) {
        return documentRepository.findByRecordTypeAndRecordIdOrderByCreatedAtAsc(type, recordId).stream()
                .map(d -> new TaxComplianceDtos.DocumentView(d.getTaxDocumentId(), d.getOriginalFileName(),
                        d.getContentType(), d.getSizeBytes(), d.getUploadedBy(), d.getCreatedAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public IncomingEmailService.StoredFile download(UUID documentId) {
        TaxDocument d = documentRepository.findById(documentId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Document not found."));
        return new IncomingEmailService.StoredFile(d.getOriginalFileName(), d.getContentType(), d.getContent());
    }
}
