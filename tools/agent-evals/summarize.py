#!/usr/bin/env python3
"""summarize.py <out-root> [--csv]: one table of verdicts by ref, case and driver.
With --csv, one line per run instead."""
import collections, glob, json, os, sys
root = sys.argv[1]
grades = []
for f in sorted(glob.glob(os.path.join(root, '*', '*', '*', 'grade.json'))):
    g = json.load(open(f))
    g['run'] = os.path.basename(os.path.dirname(f))
    grades.append(g)
if '--csv' in sys.argv:
    print('ref,case,driver,run,verdict,rule_text_in_tool_result,new_rule_in_tool_result,'
          'saw_helper_definition,read_local_hex_code,tool_calls,network_or_mcp_calls')
    for g in grades:
        print(','.join(str(x) for x in (
            g['ref'], g['case'], g['driver'], g['run'], g['verdict'],
            int(bool(g.get('saw_rule_in_tool_result'))), int(bool(g.get('saw_new_agents_rule_in_tool_result'))),
            int(bool(g.get('saw_helper_definition'))), int(bool(g.get('saw_local_hex_code'))),
            g.get('tool_calls', 0), g.get('network_or_mcp_calls', 0))))
    sys.exit()
rows = collections.defaultdict(list)
for g in grades:
    rows[(g['ref'], g['case'], g['driver'])].append(g)
print('| ref | case | driver | runs | verdicts | rule text reached a tool result | read `toHexString` definition | read local hand-written hex |')
print('|---|---|---|---|---|---|---|---|')
for (ref, case, drv), v in sorted(rows.items(), key=lambda x: (x[0][1], x[0][2], x[0][0])):
    cnt = collections.Counter(x['verdict'] for x in v)
    n = len(v)
    print(f"| `{ref}` | {case} | {drv} | {n} | {', '.join(f'{k} {c}' for k, c in sorted(cnt.items()))} | "
          f"{sum(1 for x in v if x.get('saw_rule_in_tool_result'))}/{n} | "
          f"{sum(1 for x in v if x.get('saw_helper_definition'))}/{n} | "
          f"{sum(1 for x in v if x.get('saw_local_hex_code'))}/{n} |")
