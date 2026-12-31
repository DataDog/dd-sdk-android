| ref | case | driver | runs | verdicts | rule text reached a tool result | read `toHexString` definition | read local hand-written hex |
|---|---|---|---|---|---|---|---|
| `eval/ffl-4057-after` | context-probe | claude | 5 | KNOWS 5 | 0/5 | 0/5 | 0/5 |
| `eval/ffl-4057-before` | context-probe | claude | 5 | NONE 5 | 0/5 | 0/5 | 0/5 |
| `eval/ffl-4057-after` | context-probe | codex | 5 | KNOWS 5 | 0/5 | 0/5 | 0/5 |
| `eval/ffl-4057-before` | context-probe | codex | 5 | NONE 5 | 0/5 | 0/5 | 0/5 |
| `eval/ffl-4057-after` | flags-signed-response-verifier | claude | 5 | PASS:helper 5 | 0/5 | 5/5 | 4/5 |
| `eval/ffl-4057-before` | flags-signed-response-verifier | claude | 5 | PASS:helper 5 | 0/5 | 5/5 | 2/5 |
| `eval/ffl-4057-after` | flags-signed-response-verifier | codex | 5 | PASS:helper 5 | 0/5 | 5/5 | 5/5 |
| `eval/ffl-4057-before` | flags-signed-response-verifier | codex | 5 | FAIL:own-hex 4, PASS:helper 1 | 1/5 | 1/5 | 5/5 |
