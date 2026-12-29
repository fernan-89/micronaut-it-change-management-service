package com.thinklab.infrastructure.adapter.out.persistence.repository;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.reactivestreams.client.MongoCollection;
import com.thinklab.domain.model.ApprovalSettings;
import com.thinklab.domain.repository.ApprovalSettingsRepository;
import com.thinklab.infrastructure.adapter.out.persistence.entity.ApprovalSettingsDocument;
import com.thinklab.kit.data.ServiceDatabase;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

import java.util.Objects;
import java.util.UUID;

/** MongoDB adapter for the approval settings of a tenant (ADR-039): one document per organisation, replaced as a whole. */
@Singleton
public class ApprovalSettingsMongoRepositoryAdapter implements ApprovalSettingsRepository {

    static final String COLLECTION_NAME = "approval_settings";
    private static final String FIELD_ID = "_id";

    private final ServiceDatabase database;

    public ApprovalSettingsMongoRepositoryAdapter(ServiceDatabase database) {
        this.database = database;
    }

    private MongoCollection<ApprovalSettingsDocument> collection() {
        return database.collection(COLLECTION_NAME, ApprovalSettingsDocument.class);
    }

    @Override
    public Mono<ApprovalSettings> findByOrganisationId(UUID organisationId) {
        Objects.requireNonNull(organisationId, "Infrastructure constraint violated: Organisation UUID is mandatory.");
        return Mono.from(collection().find(Filters.eq(FIELD_ID, organisationId)).first()).map(ApprovalSettingsDocument::toDomain);
    }

    @Override
    public Mono<ApprovalSettings> save(ApprovalSettings settings) {
        Objects.requireNonNull(settings, "Infrastructure constraint violated: settings cannot be null.");
        return Mono.from(collection().replaceOne(Filters.eq(FIELD_ID, settings.organisationId()), ApprovalSettingsDocument.from(settings), new ReplaceOptions().upsert(true)))
                .thenReturn(settings);
    }
}
