package uk.gov.defra.trade.imports.fish.be.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.PathType;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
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
import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SubmitNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.domain.InspectionStatus;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.exceptions.ConflictException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.exceptions.SubmissionValidationException;

@Service
public class NotificationSubmissionService {
    private static final String DECLARATION_VERSION = "v1";
    private static final String STATEMENT_CODE = "IMPORT_NOTIFICATION_DECLARATION";

    private final MongoTemplate mongoTemplate;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final JsonSchema submittedSchema;

    public NotificationSubmissionService(MongoTemplate mongoTemplate, ObjectMapper mapper, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.mapper = mapper;
        this.clock = clock;
        this.submittedSchema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(SchemaLocation.of("classpath:/schemas/fis-notification-submitted.schema.json"),
                SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).pathType(PathType.JSON_POINTER).build());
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
        boolean agentSubmission = request.agentName() != null;
        if (agentSubmission != isAgentDraft(draft)) {
            throw new ConflictException("Submission capacity must match the capacity recorded when the draft was created");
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
        draft.setNotification(prepareSubmission(draft.getNotification(), request, declaration));
        draft.setConcurrencyToken(Math.incrementExact(draft.version()));
        draft.setStatus(NotificationStatus.SUBMITTED);
        draft.setInspectionStatus(InspectionStatus.IN_PROGRESS);
        draft.setSubmittedAt(submittedAt);
        draft.setUpdatedAt(submittedAt);
        var failures = submittedSchema.validate(mapper.valueToTree(NotificationResponse.from(draft)));
        if (!failures.isEmpty()) {
            Map<String, String> errors = new HashMap<>();
            for (var failure : failures) {
                errors.put(errorPath(failure), "Does not meet the submission requirement: " + failure.getType());
            }
            throw new SubmissionValidationException(HttpStatus.UNPROCESSABLE_ENTITY, errors);
        }

        var update = new Update()
            .set("notification.declaration", declaration)
            .set("concurrencyToken", draft.version())
            .set("status", draft.getStatus())
            .set("inspectionStatus", draft.getInspectionStatus())
            .set("submittedAt", submittedAt)
            .set("updatedAt", submittedAt);
        if (agentSubmission) {
            update.set("notification.agent", draft.getNotification().agent())
                .set("notification.responsibleParty", draft.getNotification().responsibleParty());
        } else if (request.importer() != null) {
            update.set("notification.importer", draft.getNotification().importer());
        }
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

    private Notification prepareSubmission(Notification notification, SubmitNotificationRequest request,
        Map<String, Object> declaration) {
        if (request.agentName() != null) {
            notification = notification.withSubmittingAgent(request.agentName(), request.agentEmail());
        }
        Map<String, Object> importer = notification.importer();
        if (request.importer() != null) {
            importer = importer == null ? new HashMap<>() : new HashMap<>(importer);
            importer.put("name", request.importer().name());
            if (request.importer().email() != null) {
                importer.put("email", request.importer().email());
            }
        }
        return notification.withSubmission(importer, declaration);
    }

    private void validateSubmittedNotification(NotificationAggregate draft) {
        var failures = submittedSchema.validate(mapper.valueToTree(NotificationResponse.from(draft)));
        if (!failures.isEmpty()) {
            Map<String, String> errors = new HashMap<>();
            for (var failure : failures) {
                errors.put(errorPath(failure), "Does not meet the submission requirement: " + failure.getType());
            }
            throw new SubmissionValidationException(HttpStatus.UNPROCESSABLE_ENTITY, errors);
        }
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
            || current.version() - 1 != request.concurrencyToken()
            || (request.agentName() != null) != isAgentDraft(current)) {
            return false;
        }
        var notification = current.getNotification();
        var saved = notification.declaration();
        return saved != null
            && matchesContact(notification, request)
            && request.acceptedByUserId().equals(saved.get("acceptedByUserId"))
            && request.declaration().optionVersion().equals(saved.get("optionVersion"))
            && statements.equals(saved.get("statements"));
    }

    private boolean matchesContact(Notification notification, SubmitNotificationRequest request) {
        boolean agentSubmission = request.agentName() != null;
        var importer = request.importer();
        if (!agentSubmission && importer == null) {
            return true;
        }
        var contact = agentSubmission ? notification.agent() : notification.importer();
        var name = agentSubmission ? request.agentName() : importer.name();
        var email = agentSubmission ? request.agentEmail() : importer.email();
        return contact != null && name.equals(contact.get("name"))
            && (email == null || email.equals(contact.get("email")));
    }

    private boolean isAgentDraft(NotificationAggregate draft) {
        return draft.getCreatedBy() != null && "AGENT".equals(draft.getCreatedBy().get("actingAs"));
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

    static String errorPath(ValidationMessage failure) {
        String path = failure.getInstanceLocation().toString();
        String property = failure.getProperty();
        if ("not".equals(failure.getType())) {
            var forbidden = failure.getSchemaNode();
            var required = forbidden.path("required");
            if (forbidden.size() == 1 && required.isArray() && required.size() == 1) {
                property = required.get(0).textValue();
            }
        }
        return property == null ? path : path + "/" + property.replace("~", "~0").replace("/", "~1");
    }
}
