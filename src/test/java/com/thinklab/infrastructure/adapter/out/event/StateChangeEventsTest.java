package com.thinklab.infrastructure.adapter.out.event;

import com.thinklab.kit.events.OutboxEvent;
import com.thinklab.kit.events.OutboxStore;
import io.micronaut.serde.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What the platform is told when the status of a change changes (ADR-040). */
class StateChangeEventsTest {

    private final OutboxStore outbox = mock(OutboxStore.class);
    private final ObjectMapper json = mock(ObjectMapper.class);
    private final StateChangeEvents events = new StateChangeEvents(outbox, json);
    private final UUID organisation = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();

    private enum Status { DRAFT, ASSESSED, ROLLED_BACK }

    private enum Priority { P1 }

    @Test
    @DisplayName("it is opened, it changes and it ends, and nothing is said when the status stays")
    void phases() throws IOException {
        ArgumentCaptor<Object> written = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<OutboxEvent> kept = ArgumentCaptor.forClass(OutboxEvent.class);
        when(json.writeValueAsString(written.capture())).thenReturn("{}");
        when(outbox.append(kept.capture())).thenAnswer(call -> Mono.just(call.getArgument(0)));

        events.publish(organisation, id, null, Status.DRAFT, Priority.P1).block();
        events.publish(organisation, id, Status.DRAFT, Status.ASSESSED, null).block();
        events.publish(organisation, id, Status.ASSESSED, Status.ROLLED_BACK, null).block();
        events.publish(organisation, id, Status.ASSESSED, Status.ASSESSED, null).block();

        List<StateChangeEvents.StateChanged> said = written.getAllValues().stream().map(StateChangeEvents.StateChanged.class::cast).toList();
        assertEquals(List.of("change.opened", "change.changed", "change.closed"), said.stream().map(StateChangeEvents.StateChanged::type).toList());
        StateChangeEvents.StateChanged first = said.getFirst();
        assertEquals(new StateChangeEvents.StateChanged(first.eventId(), organisation, "change.opened", id, null, "DRAFT", "P1", first.occurredAt()), first);
        assertEquals("DRAFT", said.get(1).from());
        assertEquals(List.of("thinklab.it-change-management.change.state-changed", first.eventId(), "{}"), List.of(kept.getAllValues().getFirst().subject(), kept.getAllValues().getFirst().id(), kept.getAllValues().getFirst().payloadJson()));
        assertNotNull(first.occurredAt());
        verify(outbox, times(3)).append(any());
    }

    @Test
    @DisplayName("an event that cannot be kept fails nothing")
    void bestEffort() throws IOException {
        when(json.writeValueAsString(any())).thenReturn("{}");
        when(outbox.append(any())).thenReturn(Mono.error(new IllegalStateException("down")));
        events.publish(organisation, id, null, Status.DRAFT, Priority.P1).block();

        when(json.writeValueAsString(any())).thenThrow(new IOException("no"));
        events.publish(organisation, id, null, Status.DRAFT, Priority.P1).block();
        verify(outbox).append(any());
    }
}
