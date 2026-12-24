package uk.gov.defra.trade.imports.fish.be.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import uk.gov.defra.trade.imports.fish.be.domain.DocumentSet;
import uk.gov.defra.trade.imports.fish.be.domain.FileStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadedFile;
import uk.gov.defra.trade.imports.fish.be.domain.repository.DocumentSetRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@ExtendWith(MockitoExtension.class)
class DocumentContentServiceTest {
    private static final String REF = "GBN-FIS-26-PDF01";
    private static final String BUCKET = "documents";
    private static final String KEY = "arbitrary path/object+1";
    private static final GetObjectRequest REQUEST = GetObjectRequest.builder().bucket(BUCKET).key(KEY).build();

    @Mock private DocumentSetRepository sets;
    @Mock private S3Client s3;
    private DocumentContentService service;

    @BeforeEach
    void setUp() {
        service = new DocumentContentService(sets, s3, BUCKET);
    }

    @Test
    void returnsOnlyRequestedActiveNonBlankNamesWithoutReadingS3() {
        var blank = new UploadedFile("blank", "  ", null, FileStatus.COMPLETE, null, null, null,
            null, null, null, null, null, null, null);
        when(sets.findAllByNotificationReferenceNumber(REF)).thenReturn(List.of(
            set(file("removed", FileStatus.COMPLETE, BUCKET, KEY, true)),
            set(file("deleted", FileStatus.COMPLETE, BUCKET, KEY, false).withDeletedAt(Instant.now())),
            set(file("other", FileStatus.COMPLETE, BUCKET, KEY, false)),
            set(blank), set(file("doc", FileStatus.COMPLETE, null, null, false))));

        assertThat(service.documentNames(REF, Set.of("removed", "deleted", "blank", "doc")))
            .hasSize(1).containsEntry("doc", "cert.pdf");
        verifyNoInteractions(s3);
    }

    @Test
    void readsOnlyThePrefixBeforeReturningTheStreamAndUsesTheExactKey() throws Exception {
        var file = file("doc", FileStatus.COMPLETE, BUCKET, KEY, false);
        when(sets.findAllByNotificationReferenceNumber(REF)).thenReturn(List.of(
            set(file.withDeletedAt(Instant.now())), set(file)));
        byte[] bytes = "%PDF-1.7\ncert\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        var source = new ByteArrayInputStream(bytes);
        when(s3.getObject(REQUEST)).thenReturn(new ResponseInputStream<>(GetObjectResponse.builder().build(), source));

        try (var stream = service.openPdf(REF, "doc").stream()) {
            assertThat(source.available()).isPositive();
            assertThat(stream.readAllBytes()).isEqualTo(bytes);
        }
    }

    @ParameterizedTest
    @CsvSource({"other,COMPLETE,false,false,key", "doc,REJECTED,false,false,key", "doc,PENDING,false,false,key",
        "doc,COMPLETE,true,false,key", "doc,COMPLETE,false,true,key", "doc,COMPLETE,false,false,' '"})
    void unavailableFilesNeverReachS3(String id, FileStatus status, boolean removed, boolean deleted, String key) {
        var file = file(id, status, BUCKET, key, removed);
        when(sets.findAllByNotificationReferenceNumber(REF))
            .thenReturn(List.of(set(deleted ? file.withDeletedAt(Instant.now()) : file)));

        assertThatThrownBy(() -> service.openPdf(REF, "doc")).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(s3);
    }

    @Test
    void refusesAmbiguousLocationsAndOtherBuckets() {
        var match = set(file("doc", FileStatus.COMPLETE, BUCKET, KEY, false));
        when(sets.findAllByNotificationReferenceNumber(REF)).thenReturn(List.of(match, match),
            List.of(set(file("doc", FileStatus.COMPLETE, "quarantine", KEY, false))));

        assertThatThrownBy(() -> service.openPdf(REF, "doc")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.openPdf(REF, "doc")).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(s3);
    }

    @Test
    void refusesNonPdfBytesEvenWhenTheMetadataClaimsPdf() {
        when(sets.findAllByNotificationReferenceNumber(REF))
            .thenReturn(List.of(set(file("doc", FileStatus.COMPLETE, BUCKET, KEY, false))));
        var source = new ByteArrayInputStream("<html>".getBytes(StandardCharsets.US_ASCII));
        when(s3.getObject(REQUEST)).thenReturn(new ResponseInputStream<>(GetObjectResponse.builder().build(), source));

        assertThatThrownBy(() -> service.openPdf(REF, "doc")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void onlyAMissingObjectIsNotFoundAndStorageFailuresPropagate() {
        when(sets.findAllByNotificationReferenceNumber(REF))
            .thenReturn(List.of(set(file("doc", FileStatus.COMPLETE, BUCKET, KEY, false))));
        when(s3.getObject(REQUEST)).thenThrow(NoSuchKeyException.builder().statusCode(404).build())
            .thenThrow(S3Exception.builder().statusCode(503).build());

        assertThatThrownBy(() -> service.openPdf(REF, "doc")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.openPdf(REF, "doc")).isInstanceOf(S3Exception.class);
    }

    private static DocumentSet set(UploadedFile file) {
        return new DocumentSet(null, "upload", REF, Instant.now(), UploadStatus.READY, List.of(file));
    }

    private static UploadedFile file(String id, FileStatus status, String bucket, String key, boolean removed) {
        return new UploadedFile(id, "cert.pdf", null, status, null, null, "application/pdf",
            key, bucket, null, null, removed, null, null);
    }
}
