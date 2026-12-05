"""One shared way to ask Claude to research something on the web and hand back a structured answer.

Claude gets web search + web fetch (run on Anthropic's side) and one "submit" tool whose schema fixes the
shape of the answer. Returns the submitted dict, or None (with a printed reason) if the AI isn't set up or
the request didn't work.
"""
from common import load_config

DEFAULT_MODEL = "claude-opus-5-5"


def available() -> tuple[bool, str]:
    try:
        import anthropic  # noqa: F401
    except ImportError:
        return False, "the 'anthropic' Python package isn't installed yet"
    return True, ""


def structured(prompt: str, schema: dict, *, effort: str = "low", max_tokens: int = 16000) -> dict | None:
    """Ask Claude (no web access) for an answer that must match `schema`. Returns the parsed dict or None."""
    ok, why = available()
    if not ok:
        print(f"      AI step skipped: {why}.")
        return None
    import json

    import anthropic

    model = load_config().get("ai_model", DEFAULT_MODEL)
    client = anthropic.Anthropic()
    try:
        resp = client.beta.messages.create(
            model=model, max_tokens=max_tokens,
            output_config={"effort": effort, "format": {"type": "json_schema", "schema": schema}},
            betas=["server-side-fallback-2026-07-01"], fallbacks="default",
            messages=[{"role": "user", "content": prompt}],
        )
        if resp.stop_reason in ("refusal", "max_tokens"):
            print(f"      AI step stopped early ({resp.stop_reason}).")
            return None
        text = next((b.text for b in resp.content if b.type == "text"), "")
        return json.loads(text)
    except anthropic.AuthenticationError:
        print("      AI step skipped: not signed in to Anthropic yet (`ant auth login`, or set ANTHROPIC_API_KEY).")
    except anthropic.APIStatusError as e:
        print(f"      AI step failed: {e.status_code} {e.message[:160]}")
    except anthropic.APIConnectionError:
        print("      AI step failed: network error reaching Anthropic.")
    except json.JSONDecodeError:
        print("      AI step returned unreadable JSON.")
    return None


def research(prompt: str, submit_tool: dict, *, searches: int = 4, fetches: int = 4,
             effort: str = "medium") -> dict | None:
    ok, why = available()
    if not ok:
        print(f"      AI step skipped: {why}.")
        return None
    import anthropic

    model = load_config().get("ai_model", DEFAULT_MODEL)
    tools = [
        {"type": "web_search_20260209", "name": "web_search", "max_uses": searches},
        {"type": "web_fetch_20260209", "name": "web_fetch", "max_uses": fetches},
        submit_tool,
    ]
    name = submit_tool["name"]
    messages = [{"role": "user", "content": prompt}]
    client = anthropic.Anthropic()
    try:
        for _ in range(10):
            resp = client.beta.messages.create(
                model=model, max_tokens=32000, output_config={"effort": effort},
                betas=["server-side-fallback-2026-07-01"], fallbacks="default",   # retry on another model if declined
                tools=tools, messages=messages,
            )
            if resp.stop_reason == "refusal":
                print("      AI declined this request.")
                return None
            for b in resp.content:
                if b.type == "tool_use" and b.name == name:
                    return dict(b.input)
            messages.append({"role": "assistant", "content": resp.content})
            if resp.stop_reason == "pause_turn":
                continue
            if resp.stop_reason == "max_tokens":
                print("      AI answer was cut off (too long).")
                return None
            messages.append({"role": "user", "content": f"Please call {name} now with what you found."})
        print("      AI step gave up without a result.")
    except anthropic.AuthenticationError:
        print("      AI step skipped: not signed in to Anthropic yet (`ant auth login`, or set ANTHROPIC_API_KEY).")
    except anthropic.PermissionDeniedError as e:
        print(f"      AI step skipped: permission denied ({e.message[:120]}).")
    except anthropic.RateLimitError:
        print("      AI step skipped: rate limited, try again later.")
    except anthropic.APIStatusError as e:
        print(f"      AI step failed: {e.status_code} {e.message[:160]}")
    except anthropic.APIConnectionError:
        print("      AI step failed: network error reaching Anthropic.")
    return None
