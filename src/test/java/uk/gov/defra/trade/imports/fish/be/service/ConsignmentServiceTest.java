package uk.gov.defra.trade.imports.fish.be.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@ExtendWith(MockitoExtension.class)
class ConsignmentServiceTest {
    private static final String REFERENCE = "GBN-FIS-26-AXN04";

    @Mock private NotificationRepository repository;
    @Mock private MongoTemplate mongoTemplate;
    private ConsignmentService service;

    @BeforeEach
    void setUp() {
        service = new ConsignmentService(repository, mongoTemplate);
    }

    @Test
    void findsSubmittedConsignmentsUsingPaginationAndStableOrdering() {
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(List.of(new NotificationAggregate()));

        assertThat(service.findAll(10, 20)).isEqualTo("Fish values");

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(query.capture(), eq(NotificationAggregate.class));
        assertThat(query.getValue().getQueryObject()).containsEntry("status", NotificationStatus.SUBMITTED);
        assertThat(query.getValue().getSkip()).isEqualTo(20);
        assertThat(query.getValue().getLimit()).isEqualTo(10);
        assertThat(query.getValue().getSortObject())
            .containsEntry("submittedAt", -1)
            .containsEntry("id", -1);
        assertThat(query.getValue().getFieldsObject()).containsEntry("id", 1);
    }

    @Test
    void emptyConsignmentPageIsNotFound() {
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class))).thenReturn(List.of());

        assertThatThrownBy(() -> service.findAll(10, 0))
            .isInstanceOf(NotFoundException.class)
            .hasMessage("No consignments found");
    }

    @Test
    void invalidPaginationIsBadRequest() {
        assertThatThrownBy(() -> service.findAll(0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.findAll(101, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.findAll(10, -1)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void findsSubmittedConsignmentByReference() {
        when(repository.findByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(new NotificationAggregate()));

        assertThat(service.findByReference(REFERENCE)).isEqualTo("Fish values");
    }

    @Test
    void missingOrUnsubmittedReferenceIsNotFound() {
        when(repository.findByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findByReference(REFERENCE))
            .isInstanceOf(NotFoundException.class)
            .hasMessage("Consignment not found with reference: " + REFERENCE);
    }
}
