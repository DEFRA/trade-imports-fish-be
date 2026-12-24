package uk.gov.defra.trade.imports.fish.be.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import uk.gov.defra.trade.imports.fish.be.domain.FileStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadedFile;
import uk.gov.defra.trade.imports.fish.be.domain.repository.DocumentSetRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@Service
public class DocumentContentService {
    private static final byte[] PDF_HEADER = "%PDF-".getBytes(StandardCharsets.US_ASCII);

    private final DocumentSetRepository documentSets;
    private final S3Client s3;
    private final String documentsBucket;

    public DocumentContentService(DocumentSetRepository documentSets, S3Client s3,
                                  @Value("${cdp.s3.documents-bucket}") String documentsBucket) {
        this.documentSets = documentSets;
        this.s3 = s3;
        this.documentsBucket = documentsBucket;
    }

    public record PdfContent(String filename, Long contentLength, InputStream stream) {}

    PdfContent openPdf(String reference, String documentId) {
        var file = findFile(reference, documentId);
        // The persisted document set is the source of truth for the S3 object key.
        if (!documentsBucket.equals(file.s3Bucket())) {
            throw new IllegalStateException("Document is outside the configured documents bucket");
        }
        var request = GetObjectRequest.builder().bucket(documentsBucket).key(file.s3Key()).build();
        ResponseInputStream<GetObjectResponse> object;
        try {
            object = s3.getObject(request);
        } catch (NoSuchKeyException _) {
            throw new NotFoundException("No content available for document: " + documentId);
        }

        // Upload metadata is optional. Check the bytes and replay the prefix for the HTTP response.
        var stream = new PushbackInputStream(object, PDF_HEADER.length);
        try {
            byte[] prefix = stream.readNBytes(PDF_HEADER.length);
            if (!Arrays.equals(prefix, PDF_HEADER)) {
                object.abort();
                throw new NotFoundException("No PDF available for document: " + documentId);
            }
            stream.unread(prefix);
            return new PdfContent(file.filename(), object.response().contentLength(), stream);
        } catch (IOException ex) {
            object.abort();
            throw new UncheckedIOException("Failed to read the document header", ex);
        }
    }

    Map<String, String> documentNames(String reference, Set<String> documentIds) {
        if (documentIds.isEmpty()) {
            return Map.of();
        }
        return activeFiles(reference)
            .filter(file -> file.fileId() != null && documentIds.contains(file.fileId()))
            .filter(file -> StringUtils.hasText(file.filename()))
            .collect(Collectors.toMap(UploadedFile::fileId, UploadedFile::filename, (first, second) -> {
                throw new IllegalStateException("Multiple active files for the same document");
            }));
    }

    private Stream<UploadedFile> activeFiles(String reference) {
        return documentSets.findAllByNotificationReferenceNumber(reference).stream()
            .filter(set -> set.uploadStatus() == UploadStatus.READY)
            .flatMap(set -> set.files().stream())
            .filter(file -> file.fileStatus() == FileStatus.COMPLETE)
            .filter(file -> file.deletedAt() == null && !Boolean.TRUE.equals(file.removed()));
    }

    private UploadedFile findFile(String reference, String documentId) {
        var matches = activeFiles(reference)
            .filter(file -> documentId.equals(file.fileId()))
            .limit(2)
            .toList();
        if (matches.size() > 1) {
            throw new IllegalStateException("Multiple active files for the same document");
        }
        return matches.stream()
            .filter(file -> StringUtils.hasText(file.s3Bucket()) && StringUtils.hasText(file.s3Key()))
            .findFirst()
            .orElseThrow(() -> new NotFoundException("No content available for document: " + documentId));
    }
}
