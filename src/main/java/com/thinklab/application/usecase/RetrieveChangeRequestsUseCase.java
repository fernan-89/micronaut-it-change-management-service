package com.thinklab.application.usecase;

import com.thinklab.application.dto.response.ChangeRequestResponse;
import com.thinklab.application.mapper.ChangeRequestMapper;
import com.thinklab.domain.model.ChangeRequest.ChangeStatus;
import com.thinklab.domain.repository.ChangeRequestRepository;
import com.thinklab.kit.page.Page;
import com.thinklab.kit.page.PageRequest;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

import java.util.UUID;

/** Use Case for the tenant-scoped ChangeRequest collection (BIAN Behavior Qualifier: {@code retrieve}). */
@Singleton
public class RetrieveChangeRequestsUseCase {

    private static final Logger log = LoggerFactory.getLogger(RetrieveChangeRequestsUseCase.class);

    private final ChangeRequestRepository changeRequestRepository;

    public RetrieveChangeRequestsUseCase(ChangeRequestRepository changeRequestRepository) {
        this.changeRequestRepository = changeRequestRepository;
    }

    public Mono<Page<ChangeRequestResponse>> execute(UUID organisationId, ChangeStatus status, PageRequest part) {
        log.info("[USE CASE] Retrieving ChangeRequests for organisation: {} status: {}", organisationId, status);

        return changeRequestRepository.findAllByOrganisationId(organisationId, status, part)
                .map(page -> page.map(ChangeRequestMapper::toResponse));
    }
}
