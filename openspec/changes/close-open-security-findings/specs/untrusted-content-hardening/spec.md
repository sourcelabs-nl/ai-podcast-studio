## ADDED Requirements

### Requirement: A response from a host that turned internal is discarded

After every response to a fetch of an outside URL, the host SHALL be checked again before the response is used. A response SHALL be discarded when the host then resolves to a refused address.

#### Scenario: DNS answer changes between check and connection
- **WHEN** a host resolves to a public address at the check and to an internal address when the client connects
- **THEN** the fetch fails and nothing from the response is stored
