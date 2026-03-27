# eGov Payment Gateway Service (egov-pg-service) Documentation

## Overview
The `egov-pg-service` acts as a liaison between eGov applications and external payment gateways. It handles transaction initiation, reconciliation, and status lookups.

---

## 1. API Flows

### 1.1. Transaction Create (`/transaction/v1/_create`)
- **Purpose**: Initiates a new payment transaction.
- **Low-Level Flow**:
    1.  **Validation**: `TransactionValidator.validateCreateTxn` ensures:
        - Mandatory user details (UUID, name, etc.) are present in `RequestInfo`.
        - The requested gateway (e.g., AXIS, PAYTM) is active.
        - No successful or pending transactions (within a time window) already exist for the given `billId`.
        - The total amount in `taxAndPayments` matches the `txnAmount`.
        - Calls `collection-service/payments/_validate` via `PaymentsService` to verify the payment request.
    2.  **Enrichment**: `EnrichmentService.enrichCreateTransaction`:
        - Fetches the bank account for the tenant from `bankAccountRepository`.
        - Generates a unique transaction ID (`txnId`) via `egov-idgen`.
        - Creates or searches for the user via `UserService`.
        - Sets the initial status to `PENDING`.
        - Appends the `txnId` as a query parameter to the `callbackUrl`.
        - Sets `AuditDetails` (creator and timestamp).
    3.  **Gateway Interaction**:
        - If `txnAmount > 0`: Calls `GatewayService.initiateTxn`, which delegates to the specific gateway's `generateRedirectURI` (e.g., `AxisGateway`). The gateway computes a hash and assembles the redirect URI.
        - If `txnAmount == 0`: Skips the gateway, sets status to `SUCCESS`, and registers the payment in `collection-service` via `PaymentsService`.
    4.  **Persistence**: Produces Kafka records:
        - Topic: `save-pg-txns`, Payload: `TransactionRequest`.
        - Topic: `save-pg-txns-dump`, Payload: `TransactionDumpRequest` (contains the redirect URI or error details).
    5.  **Response**: Returns the enriched `Transaction` object containing the `redirectUrl`.

### 1.2. Transaction Update (`/transaction/v1/_update`)
- **Purpose**: Updates the status of a transaction, typically called by a gateway callback.
- **Low-Level Flow**:
    1.  **Validation**: `TransactionValidator.validateUpdateTxn` extracts the `txnId` from the request parameters (using gateway-specific keys) and fetches the current record from the database.
    2.  **Status Check**:
        - If not a skipped gateway transaction: Calls `GatewayService.getLiveStatus`, which delegates to the gateway's `fetchStatus`. The gateway makes a back-end call to the provider to verify the actual status and amount.
        - Maps the gateway-specific status to `TxnStatusEnum` (SUCCESS, FAILURE, PENDING).
    3.  **Enrichment**: `EnrichmentService.enrichUpdateTransaction` updates audit details and ensures all fields from the original record are preserved.
    4.  **Payment Registration**: `validator.shouldGenerateReceipt` checks if the status changed to `SUCCESS` and if the returned amount matches the original. If successful, `PaymentsService.registerPayment` is called to register the payment in `collection-service`.
    5.  **Persistence**: Produces Kafka records:
        - Topic: `update-pg-txns`, Payload: `TransactionRequest`.
        - Topic: `update-pg-txns-dump`, Payload: `TransactionDumpRequest` (contains the raw gateway response).
    6.  **Response**: Returns the updated `Transaction` status.

### 1.3. Transaction Search (`/transaction/v1/_search`)
- **Purpose**: Queries transactions based on criteria.
- **Low-Level Flow**:
    - Calls `TransactionService.getTransactions`, which uses `TransactionRepository` to query the database via `TransactionQueryBuilder` and map results with `TransactionRowMapper`.

### 1.4. Available Gateways (`/gateway/v1/_search`)
- **Purpose**: Lists all active payment gateways.
- **Low-Level Flow**:
    - `GatewayService.getActiveGateways` returns names of gateways whose `active` property is `true` in the configuration.

---

## 2. Kafka Consumers & Producers

### 2.1. Producers
| Topic Name | Trigger Site | Payload | Description |
| :--- | :--- | :--- | :--- |
| `save-pg-txns` | `TransactionService.initiateTransaction` | `org.egov.pg.models.TransactionRequest` | Stores new transaction details in the database. |
| `update-pg-txns` | `TransactionService.updateTransaction` | `org.egov.pg.models.TransactionRequest` | Updates existing transaction details in the database. |
| `save-pg-txns-dump` | `TransactionService.initiateTransaction` | `TransactionDumpRequest` | Stores raw request details/redirect URLs. |
| `update-pg-txns-dump` | `TransactionService.updateTransaction` | `TransactionDumpRequest` | Stores raw response details from the gateway. |
| `egov.core.notification.sms` | `NotificationUtil.sendSMS` | `SMSRequest` | Sends SMS notifications to users. |

*Note: The producer prepends the tenant ID to topic names (e.g., `pb-save-pg-txns`) for multi-tenant support.*

### 2.2. Consumers
- **`NotificationConsumer`**:
    - **Topic Pattern**: `(^[a-zA-Z]+-save-pg-txns|^[a-zA-Z]+-update-pg-txns)`
    - **Payload**: `HashMap` (deserialized as `org.egov.pg.web.models.TransactionRequest`).
    - **Processing Logic**:
        1.  Checks if SMS is enabled and the requester is a "SYSTEM" user.
        2.  Fetches localization messages for the tenant and module `pg-notification`.
        3.  Maps `TxnStatus` to a localized message (e.g., `PG_NOTIFICATION_SUCCESS`).
        4.  Replaces placeholders: `{amount}`, `{consumerCode}`, `{txnId}`, `{payment failure reason}`, and `{payment link}`.
        5.  Calls `billing-service` to get the `businessService` name to generate a payment link if needed.
        6.  Uses a `url-shortener` service to shorten the payment link.
        7.  Produces a record to the SMS notification topic.

**Self-Consumption**: Yes, the service consumes its own `save-pg-txns` and `update-pg-txns` records to trigger the notification flow.

---

## 3. Background Processes (Jobs)

### 3.1. Early Reconciliation Job
- **Trigger**: Quartz clustered scheduler (default: every 15 minutes).
- **Process**:
    1.  Identifies `PENDING` transactions created between 15 and 30 minutes ago.
    2.  For each, calls `TransactionService.updateTransaction` with the `txnId`.
    3.  Triggers a gateway status check and potentially finalize the transaction.

### 3.2. Daily Reconciliation Job
- **Trigger**: Quartz clustered scheduler (runs once per day).
- **Process**:
    1.  Identifies all `PENDING` transactions older than 30 minutes.
    2.  Calls `TransactionService.updateTransaction` for each to ensure any missed transactions are eventually reconciled.

### 3.3. Database Migrations
- **Trigger**: Application startup.
- **Process**: Flyway executes migration scripts located in `classpath:/db/migration/main`.
