## ADDED Requirements

### Requirement: Services listen on loopback only

The backend and the dashboard SHALL listen on `127.0.0.1` only, because the API has no login and the dashboard forwards requests to it.

#### Scenario: Request from another device
- **WHEN** a device on the same network connects to port 8085 or 3005
- **THEN** the connection is refused
