package uk.gov.defra.trade.imports.fish.be.controller.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.HashSet;
import uk.gov.defra.trade.imports.fish.be.domain.FileStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadStatus;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ValidDocumentSet.Validator.class)
public @interface ValidDocumentSet {
    String message() default "Document set must contain final upload results";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<ValidDocumentSet, CreateDocumentSetRequest> {
        @Override
        public boolean isValid(CreateDocumentSetRequest request, ConstraintValidatorContext context) {
            if (request.uploadStatus() != null && request.uploadStatus() != UploadStatus.READY) {
                context.disableDefaultConstraintViolation();
                context.buildConstraintViolationWithTemplate("must be ready")
                    .addPropertyNode("uploadStatus").addConstraintViolation();
                return false;
            }
            if (request.files() == null) {
                return true;
            }
            var fileIds = new HashSet<String>();
            int index = 0;
            for (var file : request.files()) {
                if (file != null) {
                    if (file.fileId() != null && !fileIds.add(file.normalisedFileId())) {
                        return rejectFile(context, index, "fileId", "must be unique within the document set");
                    }
                    if (!validFile(file, index, context)) {
                        return false;
                    }
                }
                index++;
            }
            return true;
        }

        private static boolean validFile(UploadedFileFields file, int index, ConstraintValidatorContext context) {
            if (file.fileStatus() == FileStatus.PENDING) {
                return rejectFile(context, index, "fileStatus", "must be complete or rejected");
            }
            if (file.fileStatus() == FileStatus.COMPLETE) {
                if (file.s3Bucket() == null || file.s3Bucket().isBlank()) {
                    return rejectFile(context, index, "s3Bucket", "must not be blank for a complete file");
                }
                if (file.s3Key() == null || file.s3Key().isBlank()) {
                    return rejectFile(context, index, "s3Key", "must not be blank for a complete file");
                }
            }
            if (file.fileStatus() == FileStatus.REJECTED && (file.s3Bucket() != null || file.s3Key() != null)) {
                return rejectFile(context, index, "fileStatus", "rejected files must not include an S3 location");
            }
            return true;
        }

        private static boolean rejectFile(ConstraintValidatorContext context, int index, String field, String message) {
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(message).addPropertyNode("files")
                .addPropertyNode(field).inIterable().atIndex(index).addConstraintViolation();
            return false;
        }
    }
}
