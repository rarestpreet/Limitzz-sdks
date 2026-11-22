# @limitzz/device-signals

Browser helper for Limitzz device signals (roadmap I9). It returns `ds1.<64 hex>`: a SHA-256 of coarse, stable
traits (timezone, top languages, rounded screen size and pixel ratio, colour depth, CPU cores, device memory,
platform, mobile flag, touch points). No canvas, WebGL, audio or font probing.

## Consent first

```ts
import { collectDeviceSignals } from '@limitzz/device-signals';

// Only after your consent / legitimate-interest basis is established for this user
const deviceFingerprint = await collectDeviceSignals({ consent: userHasConsented });
```

Without `consent: true` nothing is collected and the function returns `null`. Web Crypto is required (HTTPS or
localhost); otherwise the result is `null` too.

## Sending it

Your frontend passes the value to your backend; your backend adds it to the Limitzz check:

```json
POST /v1/check
{ "endpoint": "/api/login", "clientIp": "203.0.113.7", "userId": "u_42",
  "deviceFingerprint": "ds1.<64 hex>" }
```

Limitzz uses it only when your account opted in (`PUT /customers/me/protection` with `{"deviceSignals": true}`).
Today it enables `DEVICE` overrides (block or allow one device); more detectors will use it later.

It is a hint, not proof of identity: devices of the same model collide, and a client can send any value.

## Forwarding to Limitzz

Send the value to your own server (for example as an `X-Device-Signals` header on your API calls). Your server
passes it to Limitzz as `deviceFingerprint`; `@limitzz/express` and the Spring starter do this automatically
from that header. Limitzz uses it only when your account switched device signals on, which requires your users'
consent or another lawful basis.
