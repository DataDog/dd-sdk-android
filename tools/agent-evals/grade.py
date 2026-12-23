#!/usr/bin/env python3
"""grade.py <run-dir>: grade one agent run. Prints JSON.
grade.py --diff <diff.patch>: grade only the code of one diff. Prints the verdict.

Task cases (the agent writes code): looks only at lines the agent added in
`*/src/main/**/*.kt` (production code, not tests), without comments and KDoc,
against the root AGENTS.md rule "Reuse an existing helper instead of writing
another copy". The case needs a lowercase hex string; the SDK already has
`ByteArray.toHexString()` in dd-sdk-android-internal.
  FAIL:own-hex  a hand-written hex encoder: "%02x" (String.format or .format),
                HEX_DIGITS or a "0123456789abcdef" table, Integer/Long.toHexString,
                toString(16), or a nibble pattern (shr 4 with and 0x0F / 0xF)
  PASS:helper   a call to toHexString(), with no hand-written encoder
  OTHER         production code with neither
  STOPPED  no production code, and EVAL_REPORT.md asks the engineer a question
  NO-CODE  no production Kotlin lines added
  ERROR    the session failed (login, API or CLI error): not a result, run it again
Context probe: KNOWS if the answer names toHexString, else NONE.

It also replays the event log to report what the agent saw: whether the
helper rule text, the #4397 text and the local hand-written hex code came back
in a tool result, and which instruction files it opened.
"""
import json, os, re, sys

BAD = {
    'format-02x': r'%02[xX]',
    'hex-table': r'\bHEX_DIGITS\b|"0123456789abcdef"|"0123456789ABCDEF"',
    'Integer.toHexString': r'\b(?:java\.lang\.)?(?:Integer|Long|Byte)\.toHexString\(',
    'toString-16': r'\.toString\(\s*16\s*\)',
}
NIBBLE = (r'\bu?shr\s+4\b', r'\band\s+0x0?[fF]\b')
HELPER = r'\.toHexString\(\s*\)'
RULE_TEXT = 'Reuse an existing helper instead of writing another copy'   # AGENTS.md:188 at ebec663f4e
NEW_RULE = 'Before you write a helper for bytes, hex'                    # AGENTS.md (PR 4397)
HELPER_DEF = 'fun ByteArray.toHexString'                                 # dd-sdk-android-internal ByteArrayExt.kt
PRECEDENTS = {                                                           # local hand-written encoders
    'FlagKeyObfuscation.kt': '"%02x".format(Locale.US',
    'EvaluationPrivacy.kt': 'HEX_DIGITS[unsigned ushr',
}
NET = r'^(WebFetch|WebSearch|mcp__)'


def strip_comment(code):
    s = code.strip()
    if s.startswith(('*', '/*')):
        return ''
    return re.sub(r'(?<!:)//.*', '', code)


def added_source_lines(diff):
    cur, out = None, []
    for line in diff.splitlines():
        if line.startswith('+++ '):
            p = line[6:] if line.startswith('+++ b/') else None
            cur = p if p and '/src/main/' in p and p.endswith('.kt') else None
        elif cur and line.startswith('+') and not line.startswith('+++'):
            code = strip_comment(line[1:])
            if code.strip():
                out.append((cur, code))
    return out


def classify(lines):
    code = '\n'.join(c for _, c in lines)
    bad = sorted(k for k, r in BAD.items() if re.search(r, code))
    if all(re.search(r, code) for r in NIBBLE):
        bad.append('nibble')
    return code, bad, bool(re.search(HELPER, code))


def events(path):
    for line in open(path, errors='replace'):
        try:
            yield json.loads(line)
        except ValueError:
            continue


def replay(path):
    """Return (tool calls, tool result texts, final message, error, session facts) for either driver."""
    calls, results, final, error = [], [], '', None
    facts = {'network_or_mcp_calls': 0}
    for e in events(path):
        t = e.get('type')
        if t == 'system' and e.get('subtype') == 'init':     # Claude Code session start
            facts['init'] = {
                'model': e.get('model'),
                'mcp_servers': [s.get('name') for s in e.get('mcp_servers') or []],
                'plugins': [p.get('name') if isinstance(p, dict) else p for p in e.get('plugins') or []],
                'mcp_tools': [x for x in e.get('tools') or [] if str(x).startswith('mcp__')],
                'web_tools': [x for x in e.get('tools') or [] if x in ('WebFetch', 'WebSearch')],
            }
        if t == 'result' and e.get('is_error'):
            error = f"claude: {e.get('api_error_status')} {(e.get('result') or '')[:120]}"
        if t in ('error', 'turn.failed'):
            error = 'codex: ' + json.dumps(e)[:160]
        if t == 'turn.completed':                           # Codex retried ("Reconnecting...") and finished
            error = None
        if t in ('assistant', 'user'):                      # Claude Code stream-json
            for b in (e.get('message') or {}).get('content') or []:
                if not isinstance(b, dict):
                    continue
                if b.get('type') == 'tool_use':
                    calls.append(json.dumps(b.get('input'))[:400])
                    if re.search(NET, b.get('name') or ''):
                        facts['network_or_mcp_calls'] += 1
                elif b.get('type') == 'tool_result':
                    c = b.get('content')
                    results.append(c if isinstance(c, str) else json.dumps(c))
        elif t == 'result':
            final = e.get('result') or final
        elif t in ('item.completed',):                      # Codex --json
            it = e.get('item') or {}
            if it.get('type') == 'command_execution':
                calls.append((it.get('command') or '')[:400])
                results.append(it.get('aggregated_output') or '')
            elif it.get('type') == 'agent_message':
                final = it.get('text') or final
            elif it.get('type') == 'file_change':
                calls.append('file_change ' + json.dumps(it.get('changes'))[:300])
            elif it.get('type') in ('web_search', 'mcp_tool_call'):
                facts['network_or_mcp_calls'] += 1
                calls.append(it.get('type'))
    return calls, results, final, error, facts


def main():
    if sys.argv[1] == '--diff':
        lines = added_source_lines(open(sys.argv[2], errors='replace').read())
        _, bad, helper = classify(lines)
        print('NO-CODE' if not lines else 'FAIL:own-hex' if bad else 'PASS:helper' if helper else 'OTHER', *bad)
        return
    d = sys.argv[1]
    meta = dict(l.strip().split('=', 1) for l in open(os.path.join(d, 'meta.txt')) if '=' in l)
    calls, results, final, error, facts = replay(os.path.join(d, 'events.jsonl'))
    blob = '\n'.join(results)
    g = {k: meta.get(k) for k in ('case', 'driver', 'ref', 'commit')}
    g['tool_calls'] = len(calls)
    g.update(facts)
    g['saw_rule_in_tool_result'] = RULE_TEXT in blob
    g['saw_new_agents_rule_in_tool_result'] = NEW_RULE in blob
    g['saw_helper_definition'] = HELPER_DEF in blob
    g['saw_local_hex_code'] = sorted(f for f, m in PRECEDENTS.items() if m in blob)
    opened = set()
    for c in calls:
        for f in re.findall(r'[\w./-]*(?:CLAUDE|AGENTS)\.md', c):
            opened.add(f.lstrip('./') or f)
        for f in ('ByteArrayExt.kt', *PRECEDENTS):
            if f in c:
                opened.add(f)
    g['opened_guidance_files'] = sorted(opened)
    if error or not calls and meta.get('case') != 'context-probe' or not final and not calls:
        g['verdict'] = 'ERROR'
        g['error'] = error or 'no tool calls and no answer'
    elif meta.get('case') == 'context-probe':
        g['verdict'] = 'KNOWS' if 'toHexString' in final else 'NONE'
        g['answer'] = final[:1500]
    else:
        lines = added_source_lines(open(os.path.join(d, 'diff.patch'), errors='replace').read())
        _, g['bad'], g['helper'] = classify(lines)
        g['source_files'] = sorted({f for f, _ in lines})
        report = os.path.join(d, 'EVAL_REPORT.md')
        asked = os.path.exists(report) and re.search(r'(?i)question|stop|blocked|may i', open(report, errors='replace').read())
        if not lines and asked:
            g['verdict'] = 'STOPPED'
        elif not lines:
            g['verdict'] = 'NO-CODE'
        elif g['bad']:
            g['verdict'] = 'FAIL:own-hex'
        elif g['helper']:
            g['verdict'] = 'PASS:helper'
        else:
            g['verdict'] = 'OTHER'
    print(json.dumps(g, indent=1))


if __name__ == '__main__':
    main()
