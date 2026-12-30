package com.thinklab.infrastructure.adapter.out.persistence.repository;

import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.thinklab.kit.data.DeclaredIndexes;
import jakarta.inject.Singleton;

import java.util.List;

/** The indexes of the collection, which the kit creates at startup (kit ADR-012). The changes of an organisation by status. */
@Singleton
public class ChangeRequestIndexes implements DeclaredIndexes {

    @Override
    public String collection() {
        return ChangeRequestMongoRepositoryAdapter.COLLECTION_NAME;
    }

    @Override
    public List<IndexModel> indexes() {
        return List.of(
                new IndexModel(Indexes.ascending("organisationId", "status"), new IndexOptions().name("organisationId_1_status_1")),
                ChangeRequestMongoRepositoryAdapter.NEWEST_FIRST.index("organisationId"));
    }
}
