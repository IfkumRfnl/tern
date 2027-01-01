# Network security boundaries (`:data:net`)

Read by `FrameLimitTest` (`NetSuitesTest.kt`). Covers token handling, address policy, and hostile server limits.

## Credentials and addresses
- **Token secrecy:** Tokens are wrapped in `Secret`; `MachineToken`, `TicketUrl`, and `NotPaired` never print secrets; `ConnectFailure` records only step/status/code (no body, URL, or cause).
- **DPoP binding & rotation:** Only Keystore P-256 key-bound tokens are accepted; every HTTP/WS call signs a fresh proof. The socket is let in by token and proof in the headers of its upgrade (`HeaderDoor`), under the same address rules as HTTP; the ticket, which travels in the address, is the fallback. `OnceBody` disables OkHttp automatic retries on pairing/token exchanges; redirects and system proxies are off. `TokenDesk` (one `NetEngine` shared by `Pairing` and all `NetLink`s) prevents stale renewals or revocations from clobbering a newer pairing. Only explicit T3 auth-invalid codes during renewal revoke a pairing (`Blocked`); transient Keystore/shelf errors retry.
- **Host policy:** Plain HTTP is restricted to loopback, private, and tailnet addresses (`PlainHttp`), with DNS filtering out public IPs on local-looking names. Debug/bench builds are locked to `127.0.0.1:4783` (`HostPolicy`). Descriptor `environmentId` is verified before sending credentials and on initial configuration.
- **Known gap:** `PlainHttp.LocalOnlyDns` allows `127.0.0.0/8` and HTTPS does not inspect resolved IPs, so a hostname resolving to loopback is not yet blocked in release.

## Hostile or broken servers (frame and inflate limits)
- **Post-inflate WebSocket limit:** OkHttp 5 offers no hook to limit incoming WebSocket frames before inflating `permessage-deflate`. A message is read and inflated whole before `RpcSocket` enforces its **8 M character limit** and closes the socket (a compressed bomb can expand ~1000× before rejection). Disabling `permessage-deflate` would bound wire size via `CountingSockets` (32 MiB per message) at ~10.7× higher traffic; left enabled.
- **OOM containment:** `OutOfMemoryError` on OkHttp, network, and decode threads closes the socket and fails the request without crashing the app; crash-mid-connect marks the machine `Paused` on next start. HTTP bodies are capped (1 MiB default, 16 MiB for shell/windows after decompression).
- **Refusals & timing:** Only direct T3 pre-commit refusal tags (`Refusals.kt`) are final on first send; unknown/compound errors stay ambiguous. Server clock offset uses `Date` headers (with conservative margin on non-loopback routes). `close()` cancels the socket immediately; timed-out item look-ups are evicted from the socket table.
