package uk.gov.defra.trade.imports.fish.be.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "notifications")
@CompoundIndex(name = "inspection_submitted_port",
    def = "{'status': 1, 'submittedAt': -1, '_id': -1, 'notification.arrival.portOfEntry': 1}")
@Data
@NoArgsConstructor
public class NotificationAggregate {
    @Id
    private String id;

    @Indexed(unique = true)
    private String reference;

    private NotificationStatus status;
    private InspectionStatus inspectionStatus;
    private String organisationId;
    private Instant createdAt;
    private Instant updatedAt;
    private Notification notification;
    private String importerOrganisationId;
    private Map<String, Object> createdBy;
    private Integer concurrencyToken;
    private Instant submittedAt;
    private Instant receivedAt;
    private List<Map<String, Object>> fieldProvenance;

    @JsonIgnore
    @Setter(AccessLevel.NONE)
    private CreationRequest creationRequest;

    public record CreationRequest(String organisationId, Notification notification) {}

    public NotificationAggregate(String id, String reference, NotificationStatus status, String organisationId,
        Instant createdAt, Instant updatedAt, TransportMode mode) {
        this.id = id;
        this.reference = reference;
        this.status = status;
        this.organisationId = organisationId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.concurrencyToken = 0;
        this.notification = new Notification(new Notification.Transport(mode));
        this.creationRequest = new CreationRequest(organisationId, this.notification);
    }

    public int version() {
        return concurrencyToken == null ? 0 : concurrencyToken;
    }
}
