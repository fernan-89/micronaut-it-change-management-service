package com.thinklab.infrastructure.adapter.out.persistence.repository;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import com.mongodb.reactivestreams.client.MongoCollection;
import com.thinklab.domain.exception.ChangeRequestNotFoundException;
import com.thinklab.domain.exception.InvalidChangeRequestStatusException;
import com.thinklab.domain.model.ChangeRequest;
import com.thinklab.domain.model.ChangeRequest.ChangeRequestAuditEntry;
import com.thinklab.domain.model.ChangeRequest.ChangeStatus;
import com.thinklab.domain.model.ChangeRequest.ImpactLevel;
import com.thinklab.domain.model.ChangeRequest.RiskLevel;
import com.thinklab.domain.repository.ChangeRequestRepository;
import com.thinklab.infrastructure.adapter.out.persistence.entity.ChangeRequestDocument;
import com.thinklab.infrastructure.adapter.out.persistence.entity.ChangeRequestDocument.AuditEntryDocument;
import com.thinklab.infrastructure.adapter.out.persistence.entity.ChangeRequestDocument.ChangeRequestPersistenceMapper;
import com.thinklab.infrastructure.adapter.out.event.StateChangeEvents;
import com.thinklab.kit.data.ListOrder;
import com.thinklab.kit.data.MongoPages;
import com.thinklab.kit.data.ServiceDatabase;
import com.thinklab.kit.page.Page;
import com.thinklab.kit.page.PageRequest;
import jakarta.inject.Singleton;
import org.bson.conversions.Bson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * MongoDB Reactive Repository Adapter for the ChangeRequest aggregate, same pattern as
 * {@code WorkOrderMongoRepositoryAdapter}: every transition is a single atomic {@code $set}/{@code $push}
 * that also appends the forensic audit entry, so state and ledger can never diverge.
 */
@Singleton
public class ChangeRequestMongoRepositoryAdapter implements ChangeRequestRepository {

    private static final Logger log = LoggerFactory.getLogger(ChangeRequestMongoRepositoryAdapter.class);
    static final String COLLECTION_NAME = "change_requests";
    static final ListOrder<ChangeRequestDocument> NEWEST_FIRST = ListOrder.descending("createdAt", ChangeRequestDocument::getCreatedAt, ChangeRequestDocument::getId);
    /** The short exclusive lease a remote step (approval request, window reservation) holds on a change; not part of the domain. */
    static final String FIELD_LEASE = "remoteStepLeaseUntil";
    static final java.time.Duration REMOTE_STEP_LEASE = java.time.Duration.ofMinutes(2);
    private static final String FIELD_ID = "_id";
    private static final String FIELD_UPDATED_AT = "updatedAt";
    private static final String FIELD_AUDIT_TRAIL = "auditTrail";

    private final ServiceDatabase database;
    private final StateChangeEvents events;

    public ChangeRequestMongoRepositoryAdapter(ServiceDatabase database, StateChangeEvents events) {
        this.database = database;
        this.events = events;
    }

    private MongoCollection<ChangeRequestDocument> getCollection() {
        return database.collection(COLLECTION_NAME, ChangeRequestDocument.class);
    }

    @Override
    public Mono<ChangeRequest> create(ChangeRequest changeRequest) {
        log.debug("[PERSISTENCE] Monolithic create for ChangeRequest Aggregate: {}", changeRequest.getId());

        ChangeRequestDocument document = ChangeRequestPersistenceMapper.toDocument(changeRequest);
        return Mono.from(getCollection().insertOne(document)).flatMap(result -> events.publish(changeRequest.getOrganisationId(), changeRequest.getId(), null, changeRequest.getStatus(), changeRequest.getRiskLevel()).thenReturn(changeRequest));
    }

    @Override
    public Mono<ChangeRequest> findById(UUID id, UUID organisationId) {
        return Mono.from(getCollection().find(Filters.and(Filters.eq(FIELD_ID, id), Filters.eq("organisationId", organisationId))).first())
                .map(ChangeRequestPersistenceMapper::toDomain);
    }

    @Override
    public Mono<Page<ChangeRequest>> findAllByOrganisationId(UUID organisationId, ChangeStatus status, PageRequest part) {
        List<Bson> filters = new ArrayList<>();
        filters.add(Filters.eq("organisationId", organisationId));
        if (status != null) {
            filters.add(Filters.eq("status", status.name()));
        }

        return MongoPages.read(getCollection(), Filters.and(filters), NEWEST_FIRST, part, FIELD_AUDIT_TRAIL).map(page -> page.map(ChangeRequestPersistenceMapper::toDomain));
    }

    @Override
    public Mono<Void> updateBasicInfo(UUID id, String title, String description, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("title", title),
                Updates.set("description", description),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> updateStatus(UUID id, ChangeStatus status, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("status", status.name()),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> updateAssessment(UUID id, RiskLevel riskLevel, ImpactLevel impactLevel, ChangeStatus status, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("riskLevel", riskLevel.name()),
                Updates.set("impactLevel", impactLevel.name()),
                Updates.set("status", status.name()),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> updateRouting(UUID id, UUID approvalRequestId, ChangeStatus status, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("approvalRequestId", approvalRequestId),
                Updates.unset(FIELD_LEASE),
                Updates.set("status", status.name()),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> updateScheduling(UUID id, UUID operationWindowId, Instant plannedStart, Instant plannedEnd, ChangeStatus status, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("operationWindowId", operationWindowId),
                Updates.set("plannedStart", plannedStart),
                Updates.set("plannedEnd", plannedEnd),
                Updates.unset(FIELD_LEASE),
                Updates.set("status", status.name()),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> updateCompletion(UUID id, String implementationNotes, ChangeStatus status, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("implementationNotes", implementationNotes),
                Updates.set("status", status.name()),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> updateRollback(UUID id, String rollbackReason, ChangeStatus status, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("rollbackReason", rollbackReason),
                Updates.set("status", status.name()),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> updateClose(UUID id, String closeNotes, ChangeStatus status, ChangeRequestAuditEntry auditEntry) {
        Bson update = Updates.combine(
                Updates.set("closeNotes", closeNotes),
                Updates.set("status", status.name()),
                Updates.set(FIELD_UPDATED_AT, Instant.now()),
                Updates.push(FIELD_AUDIT_TRAIL, AuditEntryDocument.fromDomain(auditEntry))
        );
        return executeUpdate(id, auditEntry, update);
    }

    @Override
    public Mono<Void> acquireRemoteStepLease(UUID id, ChangeStatus expectedStatus) {
        Instant now = Instant.now();
        Bson guard = Filters.and(Filters.eq("status", expectedStatus.name()),
                Filters.or(Filters.exists(FIELD_LEASE, false), Filters.lt(FIELD_LEASE, now)));
        return Mono.from(getCollection().updateOne(Filters.and(Filters.eq(FIELD_ID, id), guard), Updates.set(FIELD_LEASE, now.plus(REMOTE_STEP_LEASE))))
                .flatMap(result -> result.getMatchedCount() > 0 ? Mono.<Void>empty() : missed(id, "another request is already working on this change, or it was changed"));
    }

    @Override
    public Mono<Void> releaseRemoteStepLease(UUID id) {
        return Mono.from(getCollection().updateOne(Filters.eq(FIELD_ID, id), Updates.unset(FIELD_LEASE))).then()
                .onErrorResume(failure -> Mono.empty());
    }

    /** A guarded write: the id and the status that was read. */
    private Mono<Void> executeUpdate(UUID id, ChangeRequestAuditEntry auditEntry, Bson update) {
        Bson filter = Filters.and(Filters.eq(FIELD_ID, id), Filters.eq("status", auditEntry.fromStatus().name()));
        return Mono.from(getCollection().updateOne(filter, update))
                .flatMap(result -> result.getMatchedCount() > 0 ? told(id, auditEntry) : missed(id, "the change was changed by someone else while this change was being recorded"));
    }

    /** The write names the change only by its id, so what the event needs is read, and only when the status moved. */
    private Mono<Void> told(UUID id, ChangeRequestAuditEntry entry) {
        return entry.fromStatus() == entry.toStatus() ? Mono.empty() : Mono.from(getCollection().find(Filters.eq(FIELD_ID, id)).first()).map(ChangeRequestPersistenceMapper::toDomain)
                .flatMap(change -> events.publish(change.getOrganisationId(), id, entry.fromStatus(), entry.toStatus(), change.getRiskLevel()));
    }

    /** No match is a 404 when the change does not exist and a conflict when it does (someone else got there first). */
    private Mono<Void> missed(UUID id, String why) {
        return Mono.from(getCollection().countDocuments(Filters.eq(FIELD_ID, id)))
                .flatMap(count -> count == 0
                        ? Mono.<Void>error(new ChangeRequestNotFoundException(id))
                        : Mono.<Void>error(new InvalidChangeRequestStatusException("Conflict: " + why + "; read it again and retry.")));
    }
}
