# Problem: Curl redirection to non-sandboxed paths is blocked by terminal sandbox

## Summary
When running shell commands via the terminal sandbox, certain operations fail because the sandbox enforces a policy that prevents writing/output to arbitrary filesystem locations outside its allowed boundary. This affects `curl` (and potentially other tools) that accept `-o <path>` or `-w <format> <path>`.

## What's Wrong?
- Exit code 1 instead of expected success for commands like `curl -s -o /dev/null -w "%{http_code}" https://example.com`.
- Error message: `curl: output path escapes sandbox: /dev/null` or `curl: output path escapes sandbox: /tmp/test.html`.

## Observed Problems

| Command | Expected Result | Actual Result |
|---|---|---|
| `curl -s -o /dev/null -w "%{http_code}" https://example.com` | Exit code 0, prints HTTP status code | Exit code 1 → `curl: output path escapes sandbox: /dev/null` |
| `curl -s -o /tmp/test.html https://example.com` | Downloads page to `/tmp/test.html` | Same error → `curl: output path escapes sandbox: /tmp/test.html` |

### Root Cause
The sandbox blocks writes/output to paths that appear to escape its boundaries. Paths such as `/dev/null`, `/tmp`, and even `/home/...` are considered "escaping" the sandbox boundary and cause curl (and possibly other tools) to reject them.

## Affected Commands
- `curl -o <path> <url>`
- `curl -w "<format>:<path>" <url>`
- Any tool accepting `-o` or `-w` options pointing to external paths.

## Impact
- Network downloads/tests via curl fail silently.
- Users may need to point curl to a local temporary directory inside the sandbox (e.g., `$HOME/sandbox_work/tmp.html`) instead of system temp or `/dev/null`.

## Suggested Fixes
1. Use a local temporary directory within the sandbox for curl output:
   ```bash
   mkdir -p $HOME/sandbox_work
   curl -s -o "$HOME/sandbox_work/tmp.html" https://example.com
   ```
2. Avoid `-o /dev/null` when you still want to see the response code; consider parsing the response differently or using `--output-format=json`.
3. Verify that all redirections target paths under the sandbox root.

*Report generated from terminal sandbox tests on 2026-12-19.*
