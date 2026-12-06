# CutDemoTwo 真机隔离验收指南（精简版）

## 1. 安全铁律
- 严禁将自动化验收指向 `127.0.0.1:8080` 或写入 `data/cutdemo-state.json` / `data/cutdemo-state.json.drafts`；严禁按 `java.exe` 进程名强杀（防止误杀 `8080` 服务）。
- 同一 shell 会话内以 `try / finally` 串联 `launch → doctor → drive → cleanup`，确保隔离临时目录清理且证据留存。

## 2. 标准控制器命令
```powershell
node .agents/skills/verify-cutdemotwo/scripts/verify-ctl.mjs launch --port 18091 [--auth]
node .agents/skills/verify-cutdemotwo/scripts/verify-ctl.mjs doctor --session "<sessionFile>"
node .agents/skills/verify-cutdemotwo/scripts/verify-ctl.mjs drive --session "<sessionFile>" --script <scriptName>
node .agents/skills/verify-cutdemotwo/scripts/verify-ctl.mjs cleanup --session "<sessionFile>"
```
可用脚本：`ui-preview`、`unified-workflow`、`closure-perf`、`garment-width`、`mcp-live-smoke`、`deeplink-and-cutplan`、`workflow-gate-smoke`、`drafts-inbox-and-relay`、`inspection-and-slitting`、`auth-rbac-agent-audit`、`import-export-and-benchmark`。

## 3. 验收地图锚点说明
- `scripts/workflow-closure-audit.mjs` 维度 D 要求 `frontend/src/utils/routeUtils.ts` 中的全部 `KNOWN_MODERN_ROUTES` 均在 `.agents/skills/verify-cutdemotwo/features/*.md`（非 `README.md`）YAML `routes` 清单中登记，且 `SKILL.md` 引用的脚本路径真实存在。
