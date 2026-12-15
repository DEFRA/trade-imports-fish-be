package uk.gov.defra.trade.imports.fish.be.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mongodb.ReadPreference;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.PatchNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SaveNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.domain.Arrival;
import uk.gov.defra.trade.imports.fish.be.domain.Ched;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.ExportRegion;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.ConflictException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.profile.GbnFisMapper;
import uk.gov.defra.trade.imports.fish.be.profile.GbnFisPayloadValidator;

@Service
@Slf4j
@RequiredArgsConstructor
public class NotificationService {
    private static final int MAX_REFERENCE_ATTEMPTS = 5;

    private final NotificationRepository repository;
    private final ReferenceNumberGenerator referenceNumberGenerator;
    private final MongoTemplate mongoTemplate;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final CommodityReferenceData commodityReferenceData;
    private final GbnFisMapper profileMapper;
    private final GbnFisPayloadValidator profileValidator;

    public record CreationResult(NotificationAggregate notification, boolean created) {}

    public CreationResult create(UUID key, SaveNotificationRequest request) {
        String id = key.toString();
        var existing = repository.findById(id);
        if (existing.isPresent()) {
            return replay(existing.get(), request);
        }

        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        for (int attempt = 0; attempt < MAX_REFERENCE_ATTEMPTS; attempt++) {
            NotificationAggregate notification = new NotificationAggregate(id, referenceNumberGenerator.generate(),
                NotificationStatus.DRAFT, request.organisationId(), createdAt, createdAt,
                request.notification().transport().mode());
            if (request.createdBy() != null) {
                notification.setCreatedBy(request.createdBy().metadata());
            }
            profileValidator.requireValidDraft(profileMapper.toPayload(notification));
            try {
                NotificationAggregate saved = repository.insert(notification);
                meterRegistry.counter("notification_created").increment();
                log.info("Created draft notification with id: {}", id);
                return new CreationResult(saved, true);
            } catch (DuplicateKeyException exception) {
                var concurrent = repository.findById(id);
                if (concurrent.isPresent()) {
                    return replay(concurrent.get(), request);
                }
                if (!repository.existsByReference(notification.getReference())) {
                    throw exception;
                }
                log.warn("Notification reference collision; retrying generation");
            }
        }
        throw new IllegalStateException("Unable to allocate a unique notification reference");
    }

    /** Any notification by ID, from the primary; callers check ownership themselves. */
    public NotificationAggregate findById(UUID id) {
        var notification = mongoTemplate.findOne(primaryById(id), NotificationAggregate.class);
        if (notification == null) {
            throw new NotFoundException("Notification not found with id: " + id);
        }
        return notification;
    }

    public NotificationAggregate findById(UUID id, String organisationId, NotificationStatus status) {
        var query = primaryById(id).addCriteria(Criteria.where("organisationId").is(organisationId));
        if (status != null) {
            query.addCriteria(Criteria.where("status").is(status));
        }
        var notification = mongoTemplate.findOne(query, NotificationAggregate.class);
        if (notification == null) {
            throw new NotFoundException("Notification not found with id: " + id);
        }
        return notification;
    }

    /** The organisation's notification in the GBN-FIS profile shape (version 1). */
    public ObjectNode findPayloadById(UUID id, String organisationId) {
        return profileMapper.toPayload(findById(id, organisationId, null));
    }

    public NotificationAggregate update(UUID id, PatchNotificationRequest request) {
        Query query = ownedDraft(id, request.organisationId());
        var fields = request.notification();
        Arrival arrival = fields.arrival() == null ? null : Arrival.entered(fields.arrival().portOfEntry(),
            fields.arrival().expectedArrivalDate(), fields.arrival().expectedArrivalTime());
        ExportRegion exportRegion = fields.countryOfExport() == null ? null
            : ExportRegion.fromCountryOfExport(fields.countryOfExport());
        List<Commodity> commodities = fields.commodities() == null ? null
            : commodityReferenceData.resolveSelections(fields.commodities());

        // The same conditions as the write, so a draft of another organisation or a non-draft is never read.
        NotificationAggregate current = mongoTemplate.findOne(query, NotificationAggregate.class);
        if (current == null) {
            throw missingOrNotUpdatable(id);
        }
        NotificationAggregate candidate = new NotificationAggregate();
        candidate.setReference(current.getReference());
        candidate.setStatus(current.getStatus());
        candidate.setNotification(withChanges(current.getNotification(), fields, arrival, exportRegion, commodities));
        profileValidator.requireValidDraft(profileMapper.toPayload(candidate));

        Update update = new Update();
        if (fields.transport() != null) {
            update.set("notification.transport.mode", fields.transport().mode());
        }
        if (arrival != null) {
            update.set("notification.arrival.portOfEntry", arrival.portOfEntry())
                .set("notification.arrival.expectedArrivalDate", arrival.expectedArrivalDate())
                .set("notification.arrival.expectedArrivalTime", arrival.expectedArrivalTime())
                .set("notification.arrival.expectedArrivalAt", arrival.expectedArrivalAt());
        }
        if (exportRegion != null) {
            update.set("notification.countryOfExport", fields.countryOfExport())
                .set("notification.exportRegion", exportRegion);
            if (exportRegion == ExportRegion.EU) {
                update.unset("notification.ched");
            } else {
                update.set("notification.ched.reference", fields.ched().reference());
            }
        }
        if (commodities != null) {
            update.set("notification.commodities", commodities);
        }
        update.inc("concurrencyToken", 1).currentDate("updatedAt");

        NotificationAggregate updated = mongoTemplate.findAndModify(query, update,
            FindAndModifyOptions.options().returnNew(true), NotificationAggregate.class);
        if (updated == null) {
            throw missingOrNotUpdatable(id);
        }
        meterRegistry.counter("notification_updated").increment();
        log.info("Updated draft notification with id: {}", id);
        return updated;
    }

    private RuntimeException missingOrNotUpdatable(UUID id) {
        if (!repository.existsById(id.toString())) {
            return new NotFoundException("Notification not found with id: " + id);
        }
        return new ConflictException("Only a draft belonging to the same organisation can be updated");
    }

    /** The stored notification with the patch applied, as the update below will store it. */
    private static Notification withChanges(Notification current, NotificationFields fields, Arrival arrival,
        ExportRegion exportRegion, List<Commodity> commodities) {
        Notification base = current == null ? new Notification(null) : current;
        Notification.Transport transport = base.transport();
        if (fields.transport() != null) {
            transport = transport == null ? new Notification.Transport(fields.transport().mode())
                : new Notification.Transport(fields.transport().mode(), transport.vesselName(), transport.imoNumber(),
                    transport.flightNumber(), transport.vehicleRegistration(), transport.containerNumbers(),
                    transport.transportDocumentReference());
        }
        Arrival changedArrival = base.arrival();
        if (arrival != null) {
            String borderControlPost = base.arrival() == null ? null : base.arrival().borderControlPost();
            changedArrival = new Arrival(arrival.portOfEntry(), borderControlPost, arrival.expectedArrivalDate(),
                arrival.expectedArrivalTime(), arrival.expectedArrivalAt());
        }
        String countryOfExport = base.countryOfExport();
        ExportRegion region = base.exportRegion();
        Ched ched = base.ched();
        if (exportRegion != null) {
            countryOfExport = fields.countryOfExport();
            region = exportRegion;
            ched = exportRegion == ExportRegion.EU ? null : new Ched(fields.ched().reference());
        }
        return new Notification(transport, changedArrival, base.landingType(), countryOfExport, region, ched,
            commodities == null ? base.commodities() : commodities, base.importer(), base.exporter(), base.documents(),
            base.declaration());
    }

    static Query ownedDraft(UUID id, String organisationId) {
        return primaryById(id).addCriteria(Criteria.where("organisationId").is(organisationId)
            .and("status").is(NotificationStatus.DRAFT));
    }

    static Query primaryById(UUID id) {
        return Query.query(Criteria.where("_id").is(id.toString())).withReadPreference(ReadPreference.primary());
    }

    private CreationResult replay(NotificationAggregate notification, SaveNotificationRequest request) {
        var originalRequest = notification.getCreationRequest();
        if (originalRequest == null) {
            throw new IllegalStateException("Notification is missing its original creation request");
        }
        if (notification.getStatus() != NotificationStatus.DRAFT
            || !notification.getOrganisationId().equals(request.organisationId())
            || !originalRequest.organisationId().equals(request.organisationId())
            || !Objects.equals(notification.getCreatedBy(),
                request.createdBy() == null ? null : request.createdBy().metadata())
            || originalRequest.notification().transport().mode() != request.notification().transport().mode()) {
            throw new ConflictException("Idempotency key has already been used with a different request");
        }
        log.info("Replayed draft creation with id: {}", notification.getId());
        NotificationAggregate original = new NotificationAggregate(notification.getId(), notification.getReference(),
            notification.getStatus(), notification.getOrganisationId(), notification.getCreatedAt(),
            notification.getCreatedAt(), originalRequest.notification().transport().mode());
        original.setCreatedBy(notification.getCreatedBy());
        return new CreationResult(original, false);
    }
}
