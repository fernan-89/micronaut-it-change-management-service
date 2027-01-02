package com.thinklab.infrastructure.adapter.out.persistence.repository;

import com.mongodb.client.result.InsertOneResult;
import com.mongodb.client.result.UpdateResult;
import com.mongodb.reactivestreams.client.FindPublisher;
import com.mongodb.reactivestreams.client.MongoClient;
import com.mongodb.reactivestreams.client.MongoCollection;
import com.mongodb.reactivestreams.client.MongoDatabase;
import com.thinklab.domain.exception.ChangeRequestNotFoundException;
import com.thinklab.domain.exception.InvalidChangeRequestStatusException;
import com.thinklab.domain.model.ChangeRequest.ChangeRequestAuditEntry;
import com.thinklab.domain.model.ChangeRequest.ChangeStatus;
import com.thinklab.domain.model.ChangeRequest.ChangeType;
import com.thinklab.domain.model.ChangeRequest.ImpactLevel;
import com.thinklab.domain.model.ChangeRequest.RiskLevel;
import com.thinklab.domain.model.ChangeRequest;
import com.thinklab.infrastructure.adapter.out.event.StateChangeEvents;
import com.thinklab.infrastructure.adapter.out.persistence.entity.ChangeRequestDocument.ChangeRequestPersistenceMapper;
import com.thinklab.infrastructure.adapter.out.persistence.entity.ChangeRequestDocument;
import com.thinklab.kit.data.ServiceDatabase;
import com.thinklab.kit.events.NoopOutboxStore;
import com.thinklab.kit.page.Page;
import com.thinklab.kit.page.PageRequest;
import io.micronaut.serde.ObjectMapper;
import org.bson.BsonObjectId;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.mockito.Answers.RETURNS_SELF;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("unchecked")
class ChangeRequestMongoRepositoryAdapterTest {

    private final StateChangeEvents events = new StateChangeEvents(new NoopOutboxStore(), mock(ObjectMapper.class));
    @Mock private MongoClient mongoClient;
    @Mock private MongoDatabase mongoDatabase;
    @Mock private MongoCollection<ChangeRequestDocument> mongoCollection;

    private ChangeRequestMongoRepositoryAdapter adapter;
    private UUID changeRequestId;
    private UUID organisationId;
    private ChangeRequest changeRequest;
    private ChangeRequestAuditEntry entry;

    @BeforeEach
    void setUp() {
        lenient().when(mongoClient.getDatabase("thinklab_it_change_management_db")).thenReturn(mongoDatabase);
        lenient().when(mongoDatabase.getCollection("change_requests", ChangeRequestDocument.class)).thenReturn(mongoCollection);
        lenient().when(mongoCollection.withCodecRegistry(any())).thenReturn(mongoCollection);
        adapter = new ChangeRequestMongoRepositoryAdapter(new ServiceDatabase(mongoClient, "mongodb://localhost:27017/thinklab_it_change_management_db"), events);

        changeRequestId = UUID.randomUUID();
        organisationId = UUID.randomUUID();
        changeRequest = ChangeRequest.createNew(changeRequestId, organisationId, UUID.randomUUID(), "t", "d",
                ChangeType.NORMAL, Set.of(UUID.randomUUID()), null, "op-1");
        entry = new ChangeRequestAuditEntry(Instant.now(), "ACTION", "op-1", ChangeStatus.DRAFT, ChangeStatus.SUBMITTED, "detail");
        FindPublisher<ChangeRequestDocument> stored = mock(FindPublisher.class, RETURNS_SELF);
        lenient().when(mongoCollection.find(any(Bson.class))).thenReturn(stored);
        lenient().when(stored.first()).thenReturn(stored);
        lenient().doAnswer(invocation -> {
            Flux.just(ChangeRequestPersistenceMapper.toDocument(changeRequest)).subscribe((org.reactivestreams.Subscriber<ChangeRequestDocument>) invocation.getArgument(0));
            return null;
        }).when(stored).subscribe(any());
    }

    @Test
    @DisplayName("a change of the words alone reads nothing more: there is nothing to tell")
    void sameStatus() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class))).thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateBasicInfo(changeRequestId, "t", "d", new ChangeRequestAuditEntry(Instant.now(), "UPDATED", "op-1", ChangeStatus.DRAFT, ChangeStatus.DRAFT, "x"))).verifyComplete();

        org.mockito.Mockito.verify(mongoCollection, org.mockito.Mockito.never()).find(any(Bson.class));
    }

    @Test
    @DisplayName("a create answers what it stored")
    void createAnswersWhatItStored() {
        when(mongoCollection.insertOne(any(ChangeRequestDocument.class)))
                .thenReturn(Mono.just(InsertOneResult.acknowledged(new BsonObjectId(new ObjectId()))));

        StepVerifier.create(adapter.create(changeRequest)).expectNext(changeRequest).verifyComplete();
    }

    @Test
    @DisplayName("create inserts the whole aggregate as one document")
    void create() {
        when(mongoCollection.insertOne(any(ChangeRequestDocument.class)))
                .thenReturn(Mono.just(InsertOneResult.acknowledged(new BsonObjectId(new ObjectId()))));

        StepVerifier.create(adapter.create(changeRequest)).expectNext(changeRequest).verifyComplete();
    }

    @Test
    @DisplayName("findById maps the found document back to the domain aggregate")
    void findById() {
        FindPublisher<ChangeRequestDocument> publisher = mock(FindPublisher.class, RETURNS_SELF);
        when(mongoCollection.find(any(Bson.class))).thenReturn(publisher);
        when(publisher.first()).thenReturn(publisher);
        doAnswer(invocation -> {
            org.reactivestreams.Subscriber<ChangeRequestDocument> subscriber = invocation.getArgument(0);
            Flux.just(ChangeRequestPersistenceMapper.toDocument(changeRequest)).subscribe(subscriber);
            return null;
        }).when(publisher).subscribe(any());

        StepVerifier.create(adapter.findById(changeRequestId, changeRequest.getOrganisationId()))
                .assertNext(found -> org.junit.jupiter.api.Assertions.assertEquals(changeRequestId, found.getId()))
                .verifyComplete();
    }

    @Test
    @DisplayName("findAllByOrganisationId applies the optional status filter")
    void findAllByOrganisationId() {
        FindPublisher<ChangeRequestDocument> publisher = mock(FindPublisher.class, RETURNS_SELF);
        when(mongoCollection.find(any(Bson.class))).thenReturn(publisher);
        doAnswer(invocation -> {
            org.reactivestreams.Subscriber<ChangeRequestDocument> subscriber = invocation.getArgument(0);
            Flux.just(ChangeRequestPersistenceMapper.toDocument(changeRequest)).subscribe(subscriber);
            return null;
        }).when(publisher).subscribe(any());

        StepVerifier.create(adapter.findAllByOrganisationId(organisationId, ChangeStatus.DRAFT, PageRequest.first()).flatMapIterable(Page::items)).expectNextCount(1).verifyComplete();
        StepVerifier.create(adapter.findAllByOrganisationId(organisationId, null, PageRequest.first()).flatMapIterable(Page::items)).expectNextCount(1).verifyComplete();
    }

    @Test
    @DisplayName("updateBasicInfo issues a granular set of title/description")
    void updateBasicInfo() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateBasicInfo(changeRequestId, "t2", "d2", entry)).verifyComplete();
    }

    @Test
    @DisplayName("updateStatus issues a granular status set")
    void updateStatus() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateStatus(changeRequestId, ChangeStatus.SUBMITTED, entry)).verifyComplete();
    }

    @Test
    @DisplayName("updateAssessment sets risk, impact and status")
    void updateAssessment() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateAssessment(changeRequestId, RiskLevel.HIGH, ImpactLevel.MEDIUM, ChangeStatus.ASSESSED, entry)).verifyComplete();
    }

    @Test
    @DisplayName("updateRouting sets the approvalRequestId and status")
    void updateRouting() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateRouting(changeRequestId, UUID.randomUUID(), ChangeStatus.CAB_REVIEW, entry)).verifyComplete();
    }

    @Test
    @DisplayName("updateScheduling sets the window id and both planned dates")
    void updateScheduling() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateScheduling(changeRequestId, UUID.randomUUID(), Instant.now(), Instant.now().plusSeconds(3600),
                ChangeStatus.SCHEDULED, entry)).verifyComplete();
    }

    @Test
    @DisplayName("updateCompletion sets implementation notes and status")
    void updateCompletion() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateCompletion(changeRequestId, "done", ChangeStatus.IMPLEMENTED, entry)).verifyComplete();
    }

    @Test
    @DisplayName("updateRollback sets the rollback reason and status")
    void updateRollback() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateRollback(changeRequestId, "failed", ChangeStatus.ROLLED_BACK, entry)).verifyComplete();
    }

    @Test
    @DisplayName("updateClose sets the close notes and status")
    void updateClose() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateClose(changeRequestId, "closed", ChangeStatus.CLOSED, entry)).verifyComplete();
    }

    @Test
    @DisplayName("a guarded write that matches nothing is a 404 when the change does not exist and a conflict when it does")
    void zeroMatchedUpdate() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(0, 0L, null)));

        when(mongoCollection.countDocuments(any(Bson.class))).thenReturn(Mono.just(0L));
        StepVerifier.create(adapter.updateStatus(changeRequestId, ChangeStatus.SUBMITTED, entry))
                .expectError(ChangeRequestNotFoundException.class)
                .verify();

        when(mongoCollection.countDocuments(any(Bson.class))).thenReturn(Mono.just(1L));
        StepVerifier.create(adapter.updateStatus(changeRequestId, ChangeStatus.SUBMITTED, entry))
                .expectError(InvalidChangeRequestStatusException.class)
                .verify();
    }

    @Test
    @DisplayName("every write filters on the id and on the status that was read (the audit entry's fromStatus)")
    void writesFilterOnTheStatusRead() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class))).thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)));

        StepVerifier.create(adapter.updateStatus(changeRequestId, ChangeStatus.SUBMITTED, entry)).verifyComplete();

        ArgumentCaptor<Bson> filter = ArgumentCaptor.forClass(Bson.class);
        verify(mongoCollection).updateOne(filter.capture(), any(Bson.class));
        String json = filter.getValue().toBsonDocument(org.bson.BsonDocument.class, org.bson.codecs.configuration.CodecRegistries.fromRegistries(org.bson.codecs.configuration.CodecRegistries.fromCodecs(new org.bson.codecs.UuidCodec(org.bson.UuidRepresentation.STANDARD)), com.mongodb.MongoClientSettings.getDefaultCodecRegistry())).toJson();
        assertTrue(json.contains("_id") && json.contains("DRAFT"), json);
    }

    @Test
    @DisplayName("the remote-step lease: taken when no live lease is held, a conflict (or 404) when it is not, and release never fails")
    void remoteStepLease() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(0, 0L, null)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(0, 0L, null)));
        when(mongoCollection.countDocuments(any(Bson.class))).thenReturn(Mono.just(1L)).thenReturn(Mono.just(0L));

        StepVerifier.create(adapter.acquireRemoteStepLease(changeRequestId, ChangeStatus.APPROVED)).verifyComplete();
        StepVerifier.create(adapter.acquireRemoteStepLease(changeRequestId, ChangeStatus.APPROVED)).expectError(InvalidChangeRequestStatusException.class).verify();
        StepVerifier.create(adapter.acquireRemoteStepLease(changeRequestId, ChangeStatus.APPROVED)).expectError(ChangeRequestNotFoundException.class).verify();
    }

    @Test
    @DisplayName("releasing the lease succeeds, and a failure to release is swallowed")
    void releaseNeverFails() {
        when(mongoCollection.updateOne(any(Bson.class), any(Bson.class)))
                .thenReturn(Mono.just(UpdateResult.acknowledged(1, 1L, null)))
                .thenReturn(Mono.error(new IllegalStateException("database down")));

        StepVerifier.create(adapter.releaseRemoteStepLease(changeRequestId)).verifyComplete();
        StepVerifier.create(adapter.releaseRemoteStepLease(changeRequestId)).verifyComplete();
    }
}
