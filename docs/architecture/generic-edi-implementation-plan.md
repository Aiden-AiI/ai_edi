# 实施计划

Phase 0 已通过源码确定 B/C 能力，新增 domain.genericworkflow 和 app.genericworkflow，避免 SQL 与旧专用流程文件。
Phase 1 先行为测试：不可变模型、registry、DAG、分支合并、错误传播、revision 绑定。
Phase 2 pinned Schema Registry、Mapping、validation、配置型 X12 测试节点。
Phase 3 默认关闭 admin runtime、文件证据、幂等、Mock connector、崩溃 fail closed。生产 HTTP/AS2/secret/SQL 恢复延后且不能标为完成。
Phase 4 现有 XYFlow 工程新增隔离通用设计器，真实 API 保存/校验/发布/测试/历史节点证据。
Phase 5 810 配置样例、多行/税费/负路径与 Mock 三种结果，不新增交易集专属 Java。

独立 worktree 不自动 merge/push、不修改生产配置/SQL/端点、不处理 R013。最终冻结 source hashes、patch、测试输出、OCR 官方规则和宿主增量复审结果；未执行验收明确标记。
