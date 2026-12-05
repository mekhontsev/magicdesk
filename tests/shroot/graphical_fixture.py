"""Teardown and evidence shared by MagicDesk's graphical qualification drivers."""
from fixture_cleanup import ReportedCleanup
import time


def await_observation(read, predicate, label):
    # BOUNDED_STATE_WAIT: publication and rendered content have no matching event endpoint.
    deadline = time.monotonic() + 30
    backoff = 0.05
    while True:
        value = read()
        if predicate(value):
            return value
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError(label)
        time.sleep(min(remaining, backoff))
        backoff = min(0.5, backoff * 2)


class EntryPublication:
    """Match a new catalog session without claiming a concurrent or pre-existing window."""
    def __init__(self, client, name):
        self.client, self.name = client, name
        self.before = {s["sessionId"] for s in client.call("graphics.list")["sessions"]}

    def current(self):
        matches = [s["sessionId"] for s in self.client.call("graphics.list")["sessions"]
                   if s["name"] == self.name and s["sessionId"] not in self.before]
        if len(matches) > 1:
            raise RuntimeError(f"Ambiguous session publication for {self.name}: {matches}")
        return matches[0] if matches else None

    def wait(self):
        return await_observation(self.current, lambda value: value is not None, f"No session published for {self.name}")


class FixtureCleanup(ReportedCleanup):
    def __init__(self, report):
        super().__init__(report)
        self.started = set()
        self.unconfirmed = set()

    def sessions(self, client, known, matches=None):
        ids = set(known)
        if matches is not None:
            # An accepted launch may have lost its reply. Failure to enumerate must
            # not prevent stopping already identified sessions or restoring the device.
            with self.step("discover owned sessions"):
                live = client.call("graphics.list")["sessions"]
                ids = {s["sessionId"] for s in live if s["sessionId"] in ids or matches(s)}
        for session in sorted(ids):
            with self.step(f"stop session {session}"):
                client.call("graphics.stop", {"sessionId": session})
            with self.step(f"observe session {session} removal"):
                wait_absent(client, "graphics_session_absent", sessionId=session)

    def start_session(self, client, options):
        name = options["name"]
        self.unconfirmed.add(name)
        session = client.call("graphics.start", options)["sessionId"]
        self.started.add(session)
        self.unconfirmed.remove(name)
        return session

    def stop_sessions(self, client):
        self.sessions(client, self.started, (lambda s: s["name"] in self.unconfirmed) if self.unconfirmed else None)

    def stop_session(self, client, session):
        client.call("graphics.stop", {"sessionId": session})
        wait_absent(client, "graphics_session_absent", sessionId=session)
        self.started.remove(session)

    def display(self, client, display):
        with self.step("remove owned display"):
            client.call("remove_display", {"displayId": display["id"], "uniqueId": display["uniqueId"]})
        with self.step("observe display removal"):
            wait_absent(client, "display_absent", displayId=display["id"])


def wait_absent(client, condition, **identity):
    # EVENT_WAIT: production removal event for the owned resource; timeout is a failed cleanup.
    result = client.call("wait_for_state", {"condition": condition, "timeoutMillis": 30000, **identity})
    if not result.get("matched"):
        raise RuntimeError(f"{condition} not observed for {identity}")


def read_restorable_clip(client):
    clip = client.call("clipboard.read_text")
    if not clip["truncated"] and not clip["magicDeskFileClip"] and (
            clip["access"] == "empty" and clip["itemCount"] == 0
            or clip["access"] == "available" and clip["itemCount"] == 1
            and clip["mimeTypes"] == ["text/plain"] and isinstance(clip["text"], str)):
        return clip
    raise RuntimeError("Fixture cannot restore the current clipboard")


def restore_clip(client, clip):
    if clip["itemCount"] == 0:
        client.call("clipboard.clear")
    else:
        client.call("clipboard.write_text", {"text": clip["text"], "sensitive": clip["sensitive"]})
