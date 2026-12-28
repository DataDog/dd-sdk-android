# Session Replay progress integration tests

Run `CI=true ./gradlew :reliability:single-fit:session-replay:testReleaseUnitTest`.

The suite connects the real capture orchestrator, pixel processor, admission,
in-flight index, resource resolver, and pending-image budget. A deterministic
clock/event loop replaces Android scheduling. Capture/construction, signatures,
compression, and the optional detector are controlled ports. Snapshot acceptance uses
an in-memory sink. The slow-storage cases also connect the real resource queue,
processor, hash-retention manager, and resource writer. Controlled context and
persistence queues check the 64-job bound through write completion, failure, and
quiet-screen recovery. Embedded/custom payloads bypass the event queue and share the
encoded-byte budget. At most 1,024 payloads wait for a job, leaving encoding
headroom; overflow is rejected without publishing hash membership. Stalled-storage
cases check this bound, successful drain, shutdown cleanup, and fresh admission.
Filesystem persistence and backend delivery are outside this
suite. No native inference or device rendering is claimed. Each
stable-content phase starts with one external capture request. Further captures
must come from the production recapture path, and the loop must become idle. The
resize test starts a new phase when its input changes.

The rejection cases connect core write scopes to their discardable tasks. Test
compilation is a friend of replay and core's matching build-variant classes so
internal collaborators need no public test API. The project is not published.
