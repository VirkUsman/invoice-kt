# invoice-kt

A small invoicing service in Kotlin. You create an invoice with line items and a tax rate per line, issue it to get a number, record partial payments against it, and a background job marks it overdue once the due date passes. Money is a `Long` count of minor units everywhere, so there is no floating point and no `BigDecimal` rounding surprise.

Ktor 3 on Netty, PostgreSQL 16, Flyway, HikariCP, plain JDBC on `Dispatchers.IO`, kotlinx.serialization. Built with Gradle (Kotlin DSL, wrapper committed), JDK 21.

It has never been deployed. The numbers below come from my laptop. I also started the service once against a throwaway Postgres container and replayed an idempotent create by hand.

## Try it locally

You need JDK 21 and Docker.

```sh
docker compose up -d                 # Postgres 16 on :5432, user/password/db "invoices"
./gradlew run                        # migrates on start, serves on :8080
```

```sh
curl -s -XPOST localhost:8080/invoices \
  -H 'content-type: application/json' -H 'Idempotency-Key: demo-1' \
  -d '{"customerName":"Acme","customerEmail":"ap@acme.example","currency":"USD","dueDate":"2027-01-15",
       "lines":[{"description":"Work","quantity":3,"unitPriceMinor":1999,"taxBps":825}]}'
```

That returns a draft with `subtotalMinor` 5997, `taxMinor` 495 and `totalMinor` 6492. Sending the same request again with the same key returns the same invoice and an `Idempotent-Replayed: true` header.

Environment: `DATABASE_URL` (JDBC URL), `DB_USER`, `DB_PASSWORD`, `PORT` (default 8080), `OVERDUE_SWEEP_MINUTES` (default 5).

## Endpoints

| Method and path | What it does | Errors |
|---|---|---|
| `POST /invoices` | Create a draft. Line `taxBps` is basis points, 825 is 8.25%. | 422 validation list, 400 bad JSON |
| `GET /invoices?status=&limit=&offset=` | Newest first, optional status filter. | 400 unknown status |
| `GET /invoices/{id}` | One invoice with its lines. | 404, 400 |
| `POST /invoices/{id}/issue` | Draft to issued, assigns `INV-000001` style number. | 409 if not a draft |
| `POST /invoices/{id}/payments` | Record a payment. | 409 overpayment or wrong state |
| `GET /invoices/{id}/payments` | Payment history in the order recorded. | 404 |
| `POST /invoices/{id}/void` | Void a draft or unpaid invoice. | 409 if money has arrived |
| `GET /health` | Liveness. | |

Status flow: `DRAFT` to `ISSUED` to `PARTIALLY_PAID` to `PAID`. The sweep moves `ISSUED` and `PARTIALLY_PAID` to `OVERDUE` the day after the due date. An overdue invoice still takes payments and goes to `PAID` when the balance reaches zero.

## What the 89 tests cover

All 89 pass (M, last full run on JDK 21.0.13, Colima Docker on an M-series Mac). Test execution is about 3.5 s once the Postgres container is up; a cold `./gradlew test` including Gradle start and the container is about 17 s here (M). CI runs `./gradlew test` on `ubuntu-latest` with Temurin 21.

| Suite | Tests | Needs Postgres | Covers |
|---|---|---|---|
| `MoneyTest` | 12 | no | per line tax rounding (half up), overflow reported, rate and quantity limits, totals as the sum of rounded lines |
| `InvoiceRulesTest` | 13 | no | validation messages with line indexes, status after payment, overdue boundary on the due date |
| `PeriodicTest` | 3 | no | the sweep loop under virtual time: interval, a failing run, cancellation |
| `InvoiceServiceTest` | 21 | yes | create, issue numbering, void, list and paging, partial and instalment payments, overpayment, history order |
| `OverdueTest` | 7 | yes | what the sweep touches and what it leaves alone, paying an overdue invoice |
| `IdempotencyTest` | 9 | yes | replay, key reuse on another body or endpoint, rollback leaves no key, ten simultaneous retries run once |
| `ConcurrencyTest` | 4 | yes | payments racing for one balance, racing issue calls, ten payments that all fit |
| `HttpApiTest` | 20 | yes | status codes and bodies through Ktor's test host, idempotent POSTs, eight parallel requests on one key |

The database tests share one `postgres:16-alpine` container for the whole JVM, run Flyway once, and truncate between tests. Nothing is mocked below the HTTP layer.

## Design choices

- **Tax is rounded per line, half up**, and the invoice total is the sum of the rounded lines. That way the total always equals what a printed invoice adds up to. Rounding the whole invoice at the end gives different cents on some inputs.
- **Payments lock the invoice row** (`SELECT ... FOR UPDATE`) before reading the balance. The first version did not, and the race test showed it: 8 racing payments left 12,000 minor units in `payments` against 1,500 on the invoice. A `CHECK (paid_minor <= total_minor)` stays in the schema as a second line of defence.
- **Idempotency key and the work share one transaction.** The key row is inserted with `ON CONFLICT DO NOTHING`; a concurrent retry blocks on that insert until the original commits, then reads the stored response. A request that fails (validation, overpayment) rolls the key back too, so the client can fix the payload and reuse the key. Only successful responses are remembered. The same key with a different body or endpoint is a 422.
- **Blocking JDBC runs on `Dispatchers.IO`** inside `Db.tx`, so the Netty event loop is never blocked. Coroutines are used where they fit: the transaction wrapper, the periodic sweep, and the tests that race requests.
- **The sweep is one `UPDATE ... WHERE due_date < today`**, so running two instances is harmless. The clock is injected, which is how the tests move time.
- **Payment history uses a `seq` column.** Ordering by timestamp and id shuffled payments that shared a millisecond; a full test run caught it.

## Limits

- No authentication, no multi-tenancy, no rate limiting. Anyone who can reach the port can do everything.
- One currency per invoice, no exchange rates, no credit notes, no refunds, no editing an issued invoice.
- Idempotency keys are never expired. A real deployment needs a cleanup job.
- Due dates are compared in UTC. A customer in another zone can see an invoice go overdue a few hours early or late.
- The sweep interval is a coroutine delay inside the app process, not a distributed scheduler. Two instances both sweep; the update is idempotent but wasteful.
- No load test was run. I have no throughput or latency numbers worth printing.
- Never deployed. There is no Dockerfile for the service itself, only a compose file for the database.
