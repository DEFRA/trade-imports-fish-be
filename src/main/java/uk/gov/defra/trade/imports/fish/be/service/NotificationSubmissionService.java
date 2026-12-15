package uk.gov.defra.trade.imports.fish.be.service;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SubmitNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.exceptions.ConflictException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.exceptions.SubmissionValidationException;
import uk.gov.defra.trade.imports.fish.be.profile.GbnFisMapper;
import uk.gov.defra.trade.imports.fish.be.profile.GbnFisPayloadValidator;

/** Submits a reviewed draft. Only the importer submits; the result must meet the GBN-FIS submitted schema. */
@Service
public class NotificationSubmissionService {
    private static final String DECLARATION_VERSION = "v1";
    private static final String STATEMENT_CODE = "IMPORT_NOTIFICATION_DECLARATION";

    private final MongoTemplate mongoTemplate;
    private final Clock clock;
    private final GbnFisMapper profileMapper;
    private final GbnFisPayloadValidator profileValidator;

    public NotificationSubmissionService(MongoTemplate mongoTemplate, Clock clock, GbnFisMapper profileMapper,
        GbnFisPayloadValidator profileValidator) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
        this.profileMapper = profileMapper;
        this.profileValidator = profileValidator;
    }

    public NotificationAggregate submit(UUID id, SubmitNotificationRequest request) {
        NotificationAggregate draft = findForSubmission(id);
        if (draft == null) {
            if (mongoTemplate.exists(NotificationService.primaryById(id), NotificationAggregate.class)) {
                throw new ConflictException("Only a draft can be submitted");
            }
            throw new NotFoundException("Notification not found with id: " + id);
        }
        var statements = canonicalStatements(request.declaration());
        if (matchesSubmission(draft, request, statements)) {
            return draft;
        }
        if (!draft.getOrganisationId().equals(request.organisationId()) || draft.getStatus() != NotificationStatus.DRAFT
            || draft.version() != request.concurrencyToken()) {
            throw new ConflictException("Only the reviewed draft belonging to the same organisation can be submitted");
        }
        validateDeclaration(request.declaration());

        var submittedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Map<String, Object> declaration = Map.of(
            "optionVersion", request.declaration().optionVersion(),
            "acceptedByUserId", request.acceptedByUserId(),
            "acceptedAt", submittedAt.toString(),
            "statements", statements);
        var query = NotificationService.ownedDraft(id, request.organisationId())
            .addCriteria(Criteria.where("concurrencyToken").is(draft.getConcurrencyToken()));
        var existingImporter = draft.getNotification().importer();
        Map<String, Object> importer = existingImporter == null ? new HashMap<>() : new HashMap<>(existingImporter);
        importer.put("name", request.importer().name());
        importer.put("email", request.importer().email());
        draft.setNotification(draft.getNotification().withSubmission(importer, declaration));
        draft.setConcurrencyToken(Math.incrementExact(draft.version()));
        draft.setStatus(NotificationStatus.SUBMITTED);
        draft.setSubmittedAt(submittedAt);
        draft.setUpdatedAt(submittedAt);
        Map<String, String> errors = profileValidator.submittedErrors(profileMapper.toPayload(draft));
        if (!errors.isEmpty()) {
            throw new SubmissionValidationException(HttpStatus.UNPROCESSABLE_ENTITY, errors);
        }

        var update = new Update()
            .set("notification.importer", importer)
            .set("notification.declaration", declaration)
            .set("concurrencyToken", draft.version())
            .set("status", draft.getStatus())
            .set("submittedAt", submittedAt)
            .set("updatedAt", submittedAt);
        var saved = mongoTemplate.findAndModify(query, update, FindAndModifyOptions.options().returnNew(true),
            NotificationAggregate.class);
        if (saved == null) {
            var current = findForSubmission(id);
            if (matchesSubmission(current, request, statements)) {
                return current;
            }
            throw new ConflictException("The draft changed before it could be submitted");
        }
        return saved;
    }

    private NotificationAggregate findForSubmission(UUID id) {
        return mongoTemplate.findOne(NotificationService.primaryById(id).addCriteria(
            Criteria.where("status").in(NotificationStatus.DRAFT, NotificationStatus.SUBMITTED)),
            NotificationAggregate.class);
    }

    private boolean matchesSubmission(NotificationAggregate current, SubmitNotificationRequest request,
        List<Map<String, Object>> statements) {
        if (current == null || current.getStatus() != NotificationStatus.SUBMITTED || current.getSubmittedAt() == null
            || !current.getOrganisationId().equals(request.organisationId())
            || current.version() - 1 != request.concurrencyToken()) {
            return false;
        }
        var saved = current.getNotification().declaration();
        var importer = current.getNotification().importer();
        return saved != null && importer != null
            && request.importer().name().equals(importer.get("name"))
            && request.importer().email().equals(importer.get("email"))
            && request.acceptedByUserId().equals(saved.get("acceptedByUserId"))
            && request.declaration().optionVersion().equals(saved.get("optionVersion"))
            && statements.equals(saved.get("statements"));
    }

    private List<Map<String, Object>> canonicalStatements(SubmitNotificationRequest.Declaration declaration) {
        return declaration.statements().stream()
            .sorted(Comparator.comparing(SubmitNotificationRequest.Statement::code))
            .map(statement -> Map.<String, Object>of("code", statement.code(), "accepted", statement.accepted()))
            .toList();
    }

    private void validateDeclaration(SubmitNotificationRequest.Declaration declaration) {
        if (!DECLARATION_VERSION.equals(declaration.optionVersion())) {
            throw new SubmissionValidationException(HttpStatus.BAD_REQUEST,
                Map.of("/declaration/optionVersion", "Declaration version is not approved"));
        }
        var statements = declaration.statements();
        if (statements.size() != 1 || !STATEMENT_CODE.equals(statements.getFirst().code())
            || !statements.getFirst().accepted()) {
            throw new SubmissionValidationException(HttpStatus.BAD_REQUEST,
                Map.of("/declaration/statements", "Accept the declaration exactly once"));
        }
    }
}
