# Session Replay progress integration tests

Run `CI=true ./gradlew :reliability:single-fit:session-replay:testReleaseUnitTest`.

The suite connects the real capture orchestrator, pixel processor, admission,
in-flight index, resource resolver, and pending-image budget. A deterministic
clock/event loop replaces Android scheduling. Bitmap compression and the optional
text detector are controlled ports; no native inference or device rendering is
claimed. Only the initial capture is requested externally. Subsequent captures
must come from the production recapture path, and the loop must become idle.

The test compilation is a friend of replay's release classes so internal
collaborators need no public test API. The project is not published.
