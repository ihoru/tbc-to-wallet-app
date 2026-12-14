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

## Request
- `POST <webhook URL>` (set in the app; **must be https**, Android blocks plain http for this app)
- `Content-Type: application/json; charset=utf-8`
- `Authorization: <value>`: sent exactly as the owner typed it in the app (e.g. `Bearer <secret>`). It's left out if the owner set none.
- Timeouts on the app side: 20 s to connect, 30 s to read. Reply quickly and do any slow work asynchronously.

### Body
```json
{
  "code": "SARAMZ",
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
| `code` | string | The payment code extracted from the description. Always present. |
| `amount` | string (decimal) | The amount received, positive, as the bank wrote it (`"30.00"`). Parse it as a decimal, not a float. |
| `currency` | string | ISO code, e.g. `GEL`, `USD`. |
| `description` | string | The full Description text the code was found in. |
| `date` | string (ISO-8601 UTC instant) | When the bank says the transfer happened (TBC gives Tbilisi time, converted to UTC). Never later than when the phone received it. |
| `account` | string or null | The receiving account as the bank shows it (a masked IBAN, or a card name for push). |
| `source` | `"sms"` or `"push"` | How the transaction first reached the phone. Informational only. |
| `id` | string (32 hex chars) | Stable unique id of this bank transaction in the app. **The idempotency key.** |
| `fake` | boolean | `true` = the owner typed the notification by hand in the app to test. It isn't a real payment. Don't confirm a real order for it (log it, or use it for testing). |

Only incoming money is sent, never purchases or outgoing transfers. A payment whose description doesn't match the regex isn't sent.

## Delivery semantics
- **One webhook per bank transaction.** The same payment often arrives both as a push and as an SMS. The app merges them and sends the code once. If the push (which has no description) comes first, the code is sent when the SMS arrives, usually seconds to minutes later.
- **At-least-once, not exactly-once.** A retry can repeat a request your server already processed, for example when the response was lost. **Deduplicate by `id`:** if you've already handled that `id`, return 2xx again without doing anything.
- Two separate payments with the **same code** (a customer paid twice, or paid in two parts) come with **different `id`s**. Decide in your own logic whether a second payment for one code is a top-up, a duplicate, or an error. Check `amount`/`currency` against the expected sum.

## Response handling by the app

| your response | the app does |
|---|---|
| `2xx` | Marks it sent. Never sends it again. The body is ignored. |
| `408`, `429`, `5xx`, timeout, network error | Retries automatically with exponential backoff (starting at 30 s, growing to a few hours apart) until it gets 2xx or 4xx. It waits for network. |
| `401`, `403` | Gives up and shows "check the Authorization value". The owner can tap **Resend code** after fixing it. |
| any other `4xx` | Gives up and shows the error. The owner can tap **Resend code**. |

If the owner turns the webhook off while a code is still queued (e.g. waiting for network), that code isn't sent; it shows as failed until the owner taps **Resend code**.

Redirects are followed by the HTTP client, but a 301/302 turns the POST into a GET, so point the app straight at the final URL.

## What the receiving server should do
1. Check the `Authorization` header against the configured secret. Reply `401` if it's wrong.
2. Validate the JSON. Reply `400` for a malformed body, which the app won't retry.
3. If `fake` is true, don't confirm real payments. Reply `200`.
4. If `id` was already processed, reply `200` and do nothing.
5. Find the pending payment/order by `code`, check `amount` and `currency`, mark it paid, and store `id`.
6. If the code is unknown, store it for manual review and still reply `200`. Retrying won't help, and a 4xx only makes the app show an error. Reply `4xx` only if you want the owner to see a failure on the phone.
7. Reply within a few seconds. Use `5xx` only for temporary problems you want retried.

Test request:
```
curl -X POST https://example.com/payments/confirm \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <secret>' \
  -d '{"code":"SARAMZ","amount":"30.00","currency":"GEL","description":"SARAMZ","date":"2026-12-14T06:53:03Z","account":"GE61TB****0007","source":"sms","id":"test-1","fake":true}'
```
