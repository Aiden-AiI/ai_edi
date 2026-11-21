# 846 MAP可视化配置修复（2026-10-12）

原问题：846走InventoryMappingPanel固定Profile配置表单，不提供普通MappingPanel的左右模板、字段关系或连线，难以核对执行器使用的规则。

交付：新增双栏字段树和SVG连线，复用通用MappingDrag与样式。来源为Items/data商品循环；可上传小样本XML读取实际列名/样本值（flatfile:column优先），或查看当前Profile字段模型。目标明确对应LIN05/PID05/QTY02/LIN13/CTP03和REF02，固定LIN09品牌、仓库列值=1输出REF*WS、BIA/限定符/CTT计数分别标明。拖拽或点击来源和目标修改实际Profile，仍通过原configuration PUT保存，保留所有开关及revision。仓库JSON和可视化编辑相互同步且不丢失未保存的合法编辑；错误/冲突保留输入。

846执行器仍是固定流式Profile模型。目标模板不能任意替换，来源样本不持久化，此界面不提供文件转换执行预览；未增加任何未实现的XPath/Java表达式、通用条件或循环执行能力。来源校验256KiB、DTD/实体、根结构、叶子和重复列；显示样本不上传外部服务。

验证：新增5项定向测试，完整前端135项通过；build/lint/typecheck exit 0。Maven离线package exit 0，正常重启exit 0，API健康及React首页200，新工作流chunk与构建逐字节一致。现场打开真实测试伙伴的846 MAP，只读检查1440、1920及390宽度布局和9条实际连线；未保存配置、修改工作流开关或调用发送。临时浏览器视口已恢复。

OpenCodeReview本地Delegation Mode preview/rule exit 0；Codex实际语义审查覆盖3文件（包括untracked新组件和测试），未发现新增明确高风险问题。OCR规则匹配不等于语义审查通过。本次原有tracked Diff逐字节保留，仅新增本任务修改；未提交或推送。

私有证据目录：/tmp/846-visual-mapping-fix。包括checks.json、测试/构建/package/restart日志、runtime.json、OCR原始输出、codex-review.md、reviewed.patch、manifest.json以及3种宽度截图。源码/测试文件SHA256与HEAD在manifest.json；审查Diff SHA256：`0c5e833642b80d5f16a2315f7907f36cabe954cd3578f113303820b5144d146f`。本次不扩大通用工作流V1、846生产发布、原生MySQL或伙伴联调验收范围。
