# CrossDesk port mapping PF2

This implementation follows the independently evidenced *responsibilities* of rule/model/service/flow separation. It does not copy UU Remote code or its wire protocol. UU's precise endpoint restrictions, timeout values and resource quotas are not established by the static evidence. The values below are CrossDesk choices.

## Scope and compatibility

- Both listening and target sockets are IPv4 `127.0.0.1` TCP. No public bind, UDP or arbitrary remote LAN destination is introduced.
- Existing transport dispatch continues using the `PF1:` prefix. That prefix is only an envelope: the JSON body has `type: "pf2"`, `version: 2` and independent operations. A PF1 `ports` reply never grants PF2 capability.
- The controller sends `hello` with a fresh `request`. Only a matching `hello_ack` with version 2 and `rules: true`, received within six seconds, admits rules. Unsupported/unresponsive legacy peers are explicitly refused; both endpoints must be upgraded. No legacy unscoped `open` fallback occurs.
- Host instances remain tied to the existing authorized controller identity **and transport lease**. The owner must continue checking the lease before receive/tick and discard the instance on retirement. Reopening the window does not reset the controller's process-wide ID/generation allocator.
- All frames must fit the existing 8,400-byte envelope limit (8,396-byte JSON). Data remains at most 4,096 raw bytes / 8,192 hex characters. At most four controller flows per rule and sixteen host flows per admitted transport are allowed; excess opens fail only their flow. The pre-existing shared ingress queue limit remains 64 frames and is not changed here.

## Three lifecycles

1. `Mappings::rules` is persistent configuration: ID, name, local port, target port, and last requested `desired` state. Loading never automatically re-enables a rule. Runtime stop always releases sockets even if saving desired=false fails; in that case the prior in-memory/persisted configuration stays unchanged and the UI reports the save failure. Update/duplicate/delete retain the pre-existing transactional file-save behavior. Copies receive a new ID and start disabled; their conflicting local port must be edited before enable.
2. Each enable allocates a new process-wide monotonic generation. The client is `Enabling` (UI switch can cancel), not listening. `rule_enable{rule,generation,port}` creates an explicit host rule. Only `rule_ready{rule,generation}` permits client bind/listen. A rejected/bind-failed/timed-out rule has `Failed` state and preserves its configuration. Sending `rule_ready` failure removes the host runtime rule but retains its generation tombstone.
3. Each accepted TCP connection has its own monotonic flow ID and key `(rule,generation,id)`. Connection handshake, pending write, outgoing ACK, local EOF and peer EOF are per-flow states. No single flow error clears another rule or its listener.

## Rule control

- `rule_enable` / `rule_ready`: 10-second rule admission deadline; successful admission does **not** claim the remote TCP service is available. That is checked by each later flow connection.
- `rule_disable` / `rule_disabled`: close only matching runtime generation and its flows; release local listener immediately. Disable is idempotent. Failed delivery is best effort, not an assertion of remote confirmation.
- `disable_all` / `all_disabled`: controller supplies a monotonic generation watermark from the **same allocator that created its rule generations**. Host removes rules at or below that watermark. A delayed older disable-all cannot destroy a newer generation; a delayed enable at or below the watermark cannot resurrect a rule. Host-local IDs are never compared to controller generations. Each admitted transport owns its own watermark.
- History retains at most 256 distinct rule IDs per transport; further new IDs are rejected rather than discarding tombstones. Existing IDs can be restarted with increasing generations. Active rules are limited to 16. A live rule cannot be implicitly replaced by another enable; disable it first.
- Unknown rule requests produce `error(reason=rule_unknown)` without creating sockets. Old generations produce `stale_generation`; repeat enable produces `duplicate_rule`; repeated flow open produces `duplicate_stream` and closes only that keyed flow. Unknown/late close is ignored to avoid error ping-pong.

## Flow control

- `open` creates a loopback target socket only under an admitted rule and generation. `ready` follows successful nonblocking connect. Both sides have a ten-second independent flow handshake deadline.
- `data{seq,hex}` uses a strictly increasing per-direction sequence number. There is only one unacknowledged chunk per direction. `ack{seq}` is sent after all bytes from that chunk have been accepted by the local TCP socket (not an application-level delivery acknowledgement).
- The incoming pending buffer is bounded to 4 KiB. Real socket `WSAEWOULDBLOCK` retries **only unwritten local bytes**. It has a 30-second pending-write deadline independent of the 30-second outgoing ACK deadline. Progress in one direction cannot indefinitely extend the other direction's deadline.
- The reliable transport `Send(false)` may mean data already partly or fully reached the remote transport. It is terminal for that flow: never retransmit that data frame. Best-effort scoped close cleans up a possibly delivered open. There is no cross-network data replay, resumption or retry protocol.
- `fin` marks incoming half-close; shutdown(SD_SEND) is deferred until pending bytes drain. Opposite-direction reads/output continue. The flow closes only after both FINs, no outgoing ACK wait and no pending data. `close` is idempotent.
- Error categories distinguish connect failure, handshake timeout, ACK timeout, pending-write timeout, socket read/write failure, protocol sequence errors and reliable-send failure. User-facing rule row status is separate from directory/capability status.

## UI behavior

The existing window/API types are retained. Minimize keeps the active listeners. Close invokes rule disable plus disable-all and releases local listeners. Disconnect/revocation stops local runtime state and preserves rule definitions; no reconnect replay or automatic restart occurs. Pending rule rows show remote enable negotiation, never "listening" before ready. Capability failure explicitly requests both endpoints upgrade.

## Validation and remaining integration work

`apps/desktop/tests/allowlisted_forward_test.cpp` (historical name) now exercises PF2 production classes with independent host/client objects and serialized JSON queues, real dynamically allocated loopback TCP sockets, fake clocks for deadlines and injected reliable-send failures. Run from workspace root with `deploy/optimization/test-port-forward-session.cmd`; MSVC C++20 and the existing bundled nlohmann headers are used. No SSH, remote host, service manipulation, full xmake or Slint changes are involved.

Covered: two parallel rules and multiple same-rule flows; binary request / FIN / reverse response; independent disable; disable-all watermark and late enable; unknown/duplicate/stale frames; negotiation and rule-ready expiry; per-flow withheld-ready/ACK expiry; actual TCP would-block and exact byte drain; pending-write expiry; failed open/data send without replay; connection refusal preserving rule; retired transport admission; maximum wire size.

Not claimed complete: full desktop/xmake build, two-machine authorization/transport integration, queue saturation under sustained concurrency, GUI close/minimize visual acceptance, Windows networking changes and long-duration soak. Reliable shutdown confirmation is best effort; no durable remote rule resumption, background retained rule lease or network-level retries are implemented. These are explicit limits, not claims of full UU feature/protocol compatibility.
