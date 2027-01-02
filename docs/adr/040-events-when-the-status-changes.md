# ADR-040: The Platform Is Told When One Is Opened, Changes or Ends

## Status
Accepted.

## Context
The integration hub sends what happens to the changes to the systems of each company. It cannot ask for every one of them all the time.

## Decision
- **An event for each change of status**, on `thinklab.it-change-management.change.state-changed`, through the outbox of the kit (kit ADR-003): `change.opened`, `change.changed` and `change.closed` (REJECTED, CLOSED, ROLLED_BACK or CANCELLED).
- **It carries what the thing is and how it stands**: the organisation, the id, the status before and after, when, and its risk, once assessed. Never a title, a description, a
  note or a person: a system outside the company gets it, and who needs more asks the API with a key that may read it.
- **It is told where the change is stored**, in the repository adapter, so no path that changes a status can forget it.
- **The change comes first.** The event is kept right after it, in a write of its own, as in the hardware maintenance service (its ADR-034). One that cannot be kept is logged and fails
  nothing.
- **Off unless `THINKLAB_EVENTS_ENABLED` is on**, which the editions that have the hub do.

## Consequences
- A crash between the two writes loses one event. The status in the API is always right.
- An event can arrive twice. `eventId` is the same in both.
