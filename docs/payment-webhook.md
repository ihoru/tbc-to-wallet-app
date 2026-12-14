# TBC → Wallet: payment webhook contract

The Android app "TBC → Wallet" reads TBC Bank notifications (push and SMS) on the owner's phone. When incoming money arrives and its **Description** contains a payment code (found by a regex the owner sets in the app), the app sends that code to your HTTP endpoint so the customer's payment can be confirmed automatically.

Example bank SMS:
```
Received Amount: 30.00 GEL
GE61TB****0007
2026/12/14 10:53:03
Description: SARAMZ
```
→ code `SARAMZ`. The regex's first capture group is used if it has one, otherwise the whole match.

A TBC-to-TBC card transfer comes as a different SMS, with no description and only the sender's name:
```
Deposit Money: 30.00 GEL
TBC CARD
14/12/2026
NINO BERIDZE
```
Without a code, it's sent **by sender name**: `"code": null`, `"sender": "NINO BERIDZE"`. The owner can turn this off in the app ("Send transfers without a code by sender name", on by default).

## Request
- `POST <webhook URL>` (set in the app; **must be https**, Android blocks plain http for this app)
- `Content-Type: application/json; charset=utf-8`
- `Authorization: <value>`: the value the owner typed in the app, trimmed, with a lower- or upper-case `Bearer` scheme written `Bearer` (e.g. `Bearer <secret>`). It's left out if the owner set none. Settings has **Send test request**, which posts a `fake: true` payload with `code: "TEST"` and shows the answer and the Authorization value it sent, with the secret hidden.
- Timeouts on the app side: 20 s to connect, 30 s to read. Reply quickly and do any slow work asynchronously.

### Body
```json
{
  "code": "SARAMZ",
  "sender": null,
  "amount": "30.00",
  "currency": "GEL",
  "description": "SARAMZ",
  "date": "2026-12-14T06:53:03Z",
  "account": "GE61TB****0007",
  "source": "sms",
  "id": "3f9c0a7e5b1d4c2a9e8f7a6b5c4d3e2f",
  "fake": false
}
```

| field | type | meaning |
|---|---|---|
| `code` | string or null | The payment code extracted from the description. `null` for a send by sender name. |
| `sender` | string or null | The sender's name as TBC wrote it (edges trimmed, inner runs of spaces made one; case and letters untouched, may be Georgian). Sent whenever it's known, with or without a code. `null` when unknown (a "Received Amount" SMS has no name). |
| `amount` | string (decimal) | The amount received, positive, as the bank wrote it (`"30.00"`). Parse it as a decimal, not a float. |
| `currency` | string | ISO code, e.g. `GEL`, `USD`. |
| `description` | string | The full Description text, or `""` when the transfer has none. |
| `date` | string (ISO-8601 UTC instant) | When the bank says the transfer happened (TBC gives Tbilisi time, converted to UTC). For a message with only a date ("Deposit Money"), the moment it reached the phone. |
| `account` | string or null | The receiving account as the bank shows it (a masked IBAN, or a card name for push). |
| `source` | `"sms"` or `"push"` | How the transaction first reached the phone. Informational only. |
| `id` | string (32 hex chars) | Stable unique id of this bank transaction in the app. **The idempotency key.** |
| `fake` | boolean | `true` = the owner typed the notification by hand in the app to test. It isn't a real payment. Don't confirm a real order for it (log it, or use it for testing). |

Only incoming money is sent, never purchases or outgoing transfers.

| what came in | sent? |
|---|---|
| a code in the description | yes: `code`, plus `sender` if known |
| no code, but a sender's name ("Deposit Money" SMS) | yes, when sends by name are on: `code: null`, `sender` |
| no code and no name | no |
| a purchase or outgoing transfer | no |

## Delivery semantics
- **One webhook per bank transaction.** The same payment often arrives both as a push and as an SMS. The app merges them and sends once. If the push comes first, the send waits for the SMS (usually seconds to minutes later) and uses the SMS's code or name. If the SMS has no name, the push's name is used. If a send already went out for an operation, nothing else is sent for it, by code or by name. A push that never gets its SMS isn't sent.
- **At-least-once, not exactly-once.** A retry can repeat a request your server already processed, for example when the response was lost. **Deduplicate by `id`:** if you've already handled that `id`, return 2xx again without doing anything.
- Two separate payments with the **same code** (a customer paid twice, or paid in two parts) come with **different `id`s**. Decide in your own logic whether a second payment for one code is a top-up, a duplicate, or an error. Check `amount`/`currency` against the expected sum.

## Response handling by the app
Answer with a JSON body `{"status": "...", "message": "..."}`. `message` is a short text for a person: **the app shows it on the operation** when the send isn't accepted (as `HTTP 404: <message>`). It falls back to `error`, `detail`, then `status`. With an empty or non-JSON body, only the HTTP code is shown.

| your response | the app does |
|---|---|
| `2xx` (`confirmed`, `duplicate`, `already_paid`, `fake`) | Marks it sent. Never sends it again. |
| `408`, `429`, `5xx`, timeout, network error | Retries automatically with exponential backoff (starting at 30 s, growing to a few hours apart) until it gets 2xx or 4xx. It waits for network. The operation shows `HTTP 503: <message> · trying again`. |
| `401`, `403` | Stops and shows the message plus "check the Authorization value". |
| `400`, `404`, `409`, `422`, any other `4xx` | Stops and shows `message`. No automatic retry. The owner fixes the cause and taps **Send again**, which re-sends the same `id`. This works for sends by name too. |

If the owner turns the webhook off while a send is still queued, it isn't sent. It shows as failed until the owner taps **Send again**.

**Redirects aren't followed.** A 3xx answer counts as failed, and the app shows where it redirects to (`HTTP 308: redirects to …`). Point the app straight at the final URL. A redirect would lose the Authorization header on a host change, and a 301/302 would turn the POST into a GET.

## What the receiving server should do
1. Check the `Authorization` header against the configured secret. Reply `401` if it's wrong.
2. Validate the JSON. Reply `400` for a malformed body, which the app won't retry.
3. If `fake` is true, don't confirm real payments. Reply `200`.
4. If `id` was already processed, reply `200` and do nothing.
5. Find the pending payment/order by `code`, or with `code: null` by `sender` (and `amount`). Check `amount` and `currency`, mark it paid, and store `id`. Store only confirmed `id`s, so a **Send again** after a 4xx is processed afresh.
6. If nothing matches, reply `404`/`409`/`422` with a clear `message`. The owner sees it on the phone and can send it again once it's fixed.
7. Reply within a few seconds. Use `5xx` only for temporary problems you want retried.

Test request:
```
curl -X POST https://example.com/payments/confirm \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <secret>' \
  -d '{"code":"SARAMZ","sender":null,"amount":"30.00","currency":"GEL","description":"SARAMZ","date":"2026-12-14T06:53:03Z","account":"GE61TB****0007","source":"sms","id":"test-1","fake":true}'
```
