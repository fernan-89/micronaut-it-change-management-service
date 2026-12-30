package com.thinklab.infrastructure.adapter.out.persistence;

import java.util.stream.Stream;
import java.time.Duration;
import com.thinklab.kit.page.Page;
import com.thinklab.kit.page.PageRequest;
import com.thinklab.kit.test.Containers;
import com.mongodb.client.model.Filters;
import com.mongodb.reactivestreams.client.MongoClient;
import com.thinklab.domain.exception.ChangeRequestNotFoundException;
import com.thinklab.domain.model.ChangeRequest;
import com.thinklab.domain.model.ChangeRequest.ChangeRequestAuditEntry;
import com.thinklab.domain.model.ChangeRequest.ChangeStatus;
import com.thinklab.domain.model.ChangeRequest.ChangeType;
import com.thinklab.domain.model.ChangeRequest.ImpactLevel;
import com.thinklab.domain.model.ChangeRequest.RiskLevel;
import com.thinklab.domain.repository.ChangeRequestRepository;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ChangeRequest aggregate through {@link ChangeRequestRepository} against a real MongoDB: every
 * granular update, tenant-scoped filtering, not-found handling, the database taken from
 * {@code mongodb.uri}, and the compound index
 * the kit
 * creates at startup.
 */
@MicronautTest(packages = "com.thinklab", transactional = false)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChangeRequestPersistenceIT implements TestPropertyProvider {

    private static final String DATABASE = "it_change_management_it";
    private static final String EXECUTOR = "op-1";

    @Override
    public Map<String, String> getProperties() {
        return Map.of("mongodb.uri", Containers.mongoUri(DATABASE));
    }

    @Inject
    ChangeRequestRepository changeRequests;

    @Inject
    MongoClient mongoClient;

    private static ChangeRequest newChangeRequest(UUID organisationId, UUID requesterId) {
        return ChangeRequest.createNew(UUID.randomUUID(), organisationId, requesterId, "Upgrade firmware", "desc",
                ChangeType.NORMAL, Set.of(UUID.randomUUID()), null, EXECUTOR);
    }

    private static ChangeRequestAuditEntry audit(String action, ChangeStatus from, ChangeStatus to) {
        return new ChangeRequestAuditEntry(Instant.now(), action, EXECUTOR, from, to, action + " detail");
    }

    @Test
    @DisplayName("a created ChangeRequest is read back with its INITIATED audit entry")
    void createAndFind() {
        ChangeRequest created = changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();

        ChangeRequest found = changeRequests.findById(created.getId(), created.getOrganisationId()).block();

        assertEquals(created.getTitle(), found.getTitle());
        assertEquals(ChangeStatus.DRAFT, found.getStatus());
        assertEquals(1, found.getAuditTrail().size());
        assertNotNull(found.getCreatedAt());
    }

    @Test
    @DisplayName("writes land in the database named by mongodb.uri")
    void usesTheConfiguredDatabase() {
        ChangeRequest created = changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();

        Document stored = Mono.from(mongoClient.getDatabase(DATABASE).getCollection("change_requests")
                .find(Filters.eq("_id", created.getId())).first()).block();

        assertNotNull(stored, "change request not found in " + DATABASE);
    }

    @Test
    @DisplayName("every granular update is persisted and appends its own audit entry")
    void everyGranularUpdateAppendsToTheLedger() {
        ChangeRequest created = changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();
        UUID id = created.getId();
        int initial = created.getAuditTrail().size();

        changeRequests.updateBasicInfo(id, "New title", "New desc",
                audit("UPDATED", ChangeStatus.DRAFT, ChangeStatus.DRAFT)).block();
        changeRequests.updateStatus(id, ChangeStatus.SUBMITTED, audit("SUBMITTED", ChangeStatus.DRAFT, ChangeStatus.SUBMITTED)).block();
        changeRequests.updateAssessment(id, RiskLevel.HIGH, ImpactLevel.MEDIUM, ChangeStatus.ASSESSED,
                audit("ASSESSED", ChangeStatus.SUBMITTED, ChangeStatus.ASSESSED)).block();
        UUID approvalRequestId = UUID.randomUUID();
        changeRequests.updateRouting(id, approvalRequestId, ChangeStatus.CAB_REVIEW,
                audit("ROUTED_FOR_APPROVAL", ChangeStatus.ASSESSED, ChangeStatus.CAB_REVIEW)).block();
        changeRequests.updateStatus(id, ChangeStatus.APPROVED, audit("APPROVED", ChangeStatus.CAB_REVIEW, ChangeStatus.APPROVED)).block();
        UUID windowId = UUID.randomUUID();
        Instant start = Instant.now();
        Instant end = start.plusSeconds(3600);
        changeRequests.updateScheduling(id, windowId, start, end, ChangeStatus.SCHEDULED,
                audit("SCHEDULED", ChangeStatus.APPROVED, ChangeStatus.SCHEDULED)).block();
        changeRequests.updateStatus(id, ChangeStatus.IN_PROGRESS, audit("IMPLEMENTATION_STARTED", ChangeStatus.SCHEDULED, ChangeStatus.IN_PROGRESS)).block();
        changeRequests.updateCompletion(id, "done", ChangeStatus.IMPLEMENTED,
                audit("IMPLEMENTED", ChangeStatus.IN_PROGRESS, ChangeStatus.IMPLEMENTED)).block();
        changeRequests.updateClose(id, "closed", ChangeStatus.CLOSED, audit("CLOSED", ChangeStatus.IMPLEMENTED, ChangeStatus.CLOSED)).block();

        ChangeRequest found = changeRequests.findById(id, created.getOrganisationId()).block();
        assertEquals("New title", found.getTitle());
        assertEquals(RiskLevel.HIGH, found.getRiskLevel());
        assertEquals(ImpactLevel.MEDIUM, found.getImpactLevel());
        assertEquals(approvalRequestId, found.getApprovalRequestId());
        assertEquals(windowId, found.getOperationWindowId());
        assertEquals(ChangeStatus.CLOSED, found.getStatus());
        assertEquals("done", found.getImplementationNotes());
        assertEquals("closed", found.getCloseNotes());
        assertEquals(initial + 9, found.getAuditTrail().size());
    }

    @Test
    @DisplayName("a rollback records the reason via a dedicated granular update")
    void rollbackUpdate() {
        ChangeRequest created = changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();

        changeRequests.updateRollback(created.getId(), "failed midway",
                ChangeStatus.ROLLED_BACK, audit("ROLLED_BACK", ChangeStatus.DRAFT, ChangeStatus.ROLLED_BACK)).block();

        ChangeRequest found = changeRequests.findById(created.getId(), created.getOrganisationId()).block();
        assertEquals(ChangeStatus.ROLLED_BACK, found.getStatus());
        assertEquals("failed midway", found.getRollbackReason());
    }

    @Test
    @DisplayName("listing is tenant-scoped and honours the optional status filter")
    void listingFilters() {
        UUID organisation = UUID.randomUUID();
        ChangeRequest fromOrg = changeRequests.create(newChangeRequest(organisation, UUID.randomUUID())).block();
        ChangeRequest cancelled = changeRequests.create(newChangeRequest(organisation, UUID.randomUUID())).block();
        changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();
        changeRequests.updateStatus(cancelled.getId(), ChangeStatus.CANCELLED,
                audit("CANCELLED", ChangeStatus.DRAFT, ChangeStatus.CANCELLED)).block();

        assertEquals(Set.of(fromOrg.getId(), cancelled.getId()), ids(changeRequests.findAllByOrganisationId(organisation, null, PageRequest.first()).flatMapIterable(Page::items).collectList().block()));
        assertEquals(Set.of(cancelled.getId()), ids(changeRequests.findAllByOrganisationId(organisation, ChangeStatus.CANCELLED, PageRequest.first()).flatMapIterable(Page::items).collectList().block()));
    }

    @Test
    @DisplayName("a ChangeRequest is found by id for its own organisation only: another tenant's is the same as none")
    void scopedToItsOrganisation() {
        ChangeRequest created = changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();

        assertEquals(created.getId(), changeRequests.findById(created.getId(), created.getOrganisationId()).block().getId());
        assertNull(changeRequests.findById(created.getId(), UUID.randomUUID()).block());
    }

    @Test
    @DisplayName("an unknown ChangeRequest is empty on read and ChangeRequestNotFoundException on update")
    void notFound() {
        UUID unknown = UUID.randomUUID();

        assertNull(changeRequests.findById(unknown, UUID.randomUUID()).block());
        assertThrows(ChangeRequestNotFoundException.class, () -> changeRequests.updateStatus(unknown, ChangeStatus.CANCELLED,
                audit("CANCELLED", ChangeStatus.DRAFT, ChangeStatus.CANCELLED)).block());
    }

    @Test
    @DisplayName("the compound (organisationId, status) index exists")
    void indexExists() {
        changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();

        List<Document> indexes = Flux.from(mongoClient.getDatabase(DATABASE).getCollection("change_requests").listIndexes()).collectList().block();

        assertTrue(indexes.stream().anyMatch(index -> new Document("organisationId", 1).append("status", 1)
                .equals(index.get("key", Document.class))), () -> "change_requests: " + indexes);
    }

    private static Set<UUID> ids(List<ChangeRequest> list) {
        return list.stream().map(ChangeRequest::getId).collect(Collectors.toSet());
    }

    @Test
    @DisplayName("a guarded write applies only if the change still has the status that was read: otherwise 409, and a 404 only when it does not exist")
    void guardedWrites() {
        ChangeRequest created = changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();
        changeRequests.updateStatus(created.getId(), ChangeStatus.CANCELLED, audit("CANCELLED", ChangeStatus.DRAFT, ChangeStatus.CANCELLED)).block();

        assertThrows(com.thinklab.domain.exception.InvalidChangeRequestStatusException.class,
                () -> changeRequests.updateStatus(created.getId(), ChangeStatus.SUBMITTED, audit("SUBMITTED", ChangeStatus.DRAFT, ChangeStatus.SUBMITTED)).block());
        assertEquals(ChangeStatus.CANCELLED, changeRequests.findById(created.getId(), created.getOrganisationId()).block().getStatus());
    }

    @Test
    @DisplayName("the remote-step lease is exclusive, is given back by release and by the write that finishes the step, and is refused when the status moved")
    void remoteStepLease() {
        ChangeRequest created = changeRequests.create(newChangeRequest(UUID.randomUUID(), UUID.randomUUID())).block();

        changeRequests.acquireRemoteStepLease(created.getId(), ChangeStatus.DRAFT).block();
        assertThrows(com.thinklab.domain.exception.InvalidChangeRequestStatusException.class,
                () -> changeRequests.acquireRemoteStepLease(created.getId(), ChangeStatus.DRAFT).block());
        changeRequests.releaseRemoteStepLease(created.getId()).block();
        changeRequests.acquireRemoteStepLease(created.getId(), ChangeStatus.DRAFT).block();
        changeRequests.updateRouting(created.getId(), UUID.randomUUID(), ChangeStatus.CAB_REVIEW, audit("ROUTED", ChangeStatus.DRAFT, ChangeStatus.CAB_REVIEW)).block();
        assertThrows(com.thinklab.domain.exception.InvalidChangeRequestStatusException.class,
                () -> changeRequests.acquireRemoteStepLease(created.getId(), ChangeStatus.DRAFT).block());
        changeRequests.acquireRemoteStepLease(created.getId(), ChangeStatus.CAB_REVIEW).block();
        assertThrows(ChangeRequestNotFoundException.class, () -> changeRequests.acquireRemoteStepLease(UUID.randomUUID(), ChangeStatus.DRAFT).block());
        changeRequests.releaseRemoteStepLease(UUID.randomUUID()).block();
    }

    @Test
    @DisplayName("the list comes in parts, newest first: what is created in between repeats nothing and leaves nothing out")
    void changeRequestsInParts() {
        UUID organisation = UUID.randomUUID();
        List<UUID> stored = Flux.range(0, 5).delayElements(Duration.ofMillis(5)).concatMap(i -> changeRequests.create(newChangeRequest(organisation, UUID.randomUUID()))).map(ChangeRequest::getId).collectList().block();

        Page<ChangeRequest> first = changeRequests.findAllByOrganisationId(organisation, null, PageRequest.of(2, null)).block();
        changeRequests.create(newChangeRequest(organisation, UUID.randomUUID())).block();
        Page<ChangeRequest> second = changeRequests.findAllByOrganisationId(organisation, null, PageRequest.of(2, first.next())).block();
        Page<ChangeRequest> last = changeRequests.findAllByOrganisationId(organisation, null, PageRequest.of(2, second.next())).block();

        List<UUID> read = Stream.of(first, second, last).flatMap(part -> part.items().stream()).map(ChangeRequest::getId).toList();
        assertEquals(stored.reversed(), read);
        assertNull(last.next());
    }
}
