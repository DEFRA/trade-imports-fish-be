package uk.gov.defra.trade.imports.fish.be.domain.repository;

import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.ReadPreference;
import org.springframework.stereotype.Repository;

import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;

@Repository
@ReadPreference("primary")
public interface NotificationRepository extends MongoRepository<NotificationAggregate, String> {
    boolean existsByReference(String reference);

    @Query(fields = """
        {'reference': 1, 'status': 1, 'inspectionStatus': 1, 'submittedAt': 1,
         'notification.arrival.portOfEntry': 1, 'notification.arrival.expectedArrivalAt': 1,
         'notification.transport.mode': 1, 'notification.transport.vesselName': 1,
         'notification.transport.imoNumber': 1, 'notification.transport.containerNumbers': 1,
         'notification.importer.name': 1, 'notification.importer.eori': 1,
         'notification.countryOfExport': 1,
         'notification.commodities.commodityCode': 1, 'notification.commodities.description': 1,
         'notification.commodities.totalNetWeightKg': 1,
         'notification.commodities.species.speciesCode': 1, 'notification.commodities.species.commonName': 1,
         'notification.commodities.species.scientificName': 1, 'notification.commodities.species.netWeightKg': 1,
         'notification.documents': 1}""")
    Optional<NotificationAggregate> findDetailByReferenceAndStatus(String reference, NotificationStatus status);

    @Query(fields = """
        {'reference': 1,
         'notification.arrival.portOfEntry': 1, 'notification.arrival.expectedArrivalDate': 1,
         'notification.transport.mode': 1, 'notification.transport.vesselName': 1,
         'notification.transport.imoNumber': 1, 'notification.transport.containerNumbers': 1,
         'notification.transport.transportDocumentReference': 1,
         'notification.countryOfExport': 1,
         'notification.exporter.name': 1, 'notification.exporter.address': 1,
         'notification.importer.name': 1, 'notification.importer.contactName': 1,
         'notification.importer.eori': 1, 'notification.importer.email': 1,
         'notification.importer.phone': 1, 'notification.importer.address': 1,
         'notification.agent.name': 1, 'notification.agent.contactName': 1,
         'notification.agent.eori': 1, 'notification.agent.email': 1,
         'notification.agent.phone': 1, 'notification.agent.address': 1,
         'notification.commodities.commodityCode': 1, 'notification.commodities.description': 1,
         'notification.commodities.totalNetWeightKg': 1,
         'notification.commodities.totalNetFisheryProductWeightKg': 1,
         'notification.commodities.species.speciesCode': 1, 'notification.commodities.species.commonName': 1,
         'notification.commodities.species.scientificName': 1, 'notification.commodities.species.netWeightKg': 1,
         'notification.commodities.species.netFisheryProductWeightKg': 1,
         'notification.documents': 1}""")
    Optional<NotificationAggregate> findCertificateByReferenceAndStatus(String reference, NotificationStatus status);
}
