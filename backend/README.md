# Backend

One Spring Boot application that runs as two processes, chosen by profile:

- `api` serves customers, staff and signed events. It can authorise a refund but has no gateway key.
- `worker` sends refunds, follows up unclear ones, expires tickets and exports the audit log.

Add `demo` to `api` to load synthetic data. The database must be empty the first time.

## Tests

The tests need a PostgreSQL they can wipe. The database name must contain `test`.

```bash
docker run --rm -d --name shopnest-test-db -p 5432:5432 \
  -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=shopnest_test postgres:16-alpine
mvn test
```

To use another server, set `TEST_DB_URL`, `TEST_DB_USER` and `TEST_DB_PASSWORD`.

## Where to look first

| File | Why |
| --- | --- |
| `refund/RefundService.java` | The single decision that authorises a refund |
| `refund/Ledger.java` | Lock order and every balance change |
| `refund/RefundWorker.java` | The send boundary, and what happens after a crash |
| `refund/Settlement.java` | How provider evidence settles a refund |
| `refund/Eligibility.java` | Policy rules as plain code |
| `db/migration/V1__schema.sql` | The constraints and triggers that hold even if the code is wrong |
