# CutDemoTwo 协作准则

## 工作原则
- 先搜入口、调用链与测试再改码，不把设计文档当已实现能力。
- 最小修改与单向分层：契约←算法←业务←HTTP；通用画布禁访 store/API；Controller 禁向契约暴露 `persistence.*`。
- 领域底线：未排入≠数学无解；预览/校验禁改库存或递增 revision；复检判废禁恢复已消耗母卷或跳过台账守恒。
- 测试汇报须含「发现/执行/成功/失败/跳过」实数；零执行或跳过不算通过，严禁弱化门禁或基准阈值。

## 构建与门禁
- 后端：`.\mvnw.cmd test`、`.\mvnw.cmd -Pslitting-sdk -DskipTests package`
- 前端：`npm run typecheck --prefix frontend`、`npm test --prefix frontend`、`npm run build --prefix frontend`
- 审计与基准：`node scripts/arch-coupling-audit.mjs --fail-on-cycle`、`node scripts/workflow-closure-audit.mjs --fail`、`node --test src/test/js/*.test.mjs scripts/*.test.mjs benchmark/*.test.mjs`、`node benchmark/gate.mjs --set v2-gate --auth`

## 运行、库存与交付
- 自动化验收禁指 `8080` 端口或写入 `data/cutdemo-state.json`（保持 SHA-256 零变动与 `.playwright-mcp/` 未追踪）。
- 仅暂存提交本批变更（`<type>：<中文描述>`）；本地验收须打包重启 `8080` 验证 `/api/health`。
