# Java 核心链路测试门禁

使用 JDK 17 和 Maven，在真实项目根目录执行。脚本也可从其他目录使用绝对路径调用，自动定位仓库。前端建设单独验证，以下命令跳过前端构建。

## 默认测试

`mvn -DskipFrontend=true test`

应用模块现在默认运行测试。ApiTest已迁移到JUnit Jupiter，应用模块没有发现测试会报错；测试失败不得忽略。打包也默认测试；明确需要跳过时仍可使用 `mvn package -DskipTests`，该结果不算质量门禁通过。

## 固定回归入口

- 功能回归：`./scripts/test-java.sh functional`。关闭AS2 wire及负载测试。
- 协议回归：`./scripts/test-java.sh protocol`。功能用例加本地AS2网络收发测试，关闭负载测试。
- 负载回归：`./scripts/test-java.sh load`。功能、协议和负载测试全部开启，按机器资源单独运行。

不传参数等价于functional；未知模式或多余参数返回2。Maven失败原样作为脚本退出码。脚本强制运行测试并拒绝忽略失败，没有传递任意Maven参数的入口。

本地离线缓存完整时：`MAVEN_OFFLINE=true ./scripts/test-java.sh protocol`。
JAVA_HOME由调用环境提供，不在项目中硬编码开发者路径。

协议测试使用本地监听端口、临时证书和H2，不向真实分销商发送报文。负载测试可能明显占用CPU和内存，故不进入默认功能门禁。全量协议测试与仅功能测试的跳过数不同，不能将跳过统计成通过。

## 检查报告

查看各模块target/surefire-reports中的TEST-*.xml及文本报告，区分tests、failures、errors、skipped。修改前后的旧报告不能混用：以本次命令实际执行的类及时间为准。ApiTest报告必须存在且执行1项；As2ApiTest等核心回归报告必须被实际更新。

核心链路改动至少运行protocol，负载或并发策略变化再运行load。单项诊断可直接使用Maven -Dtest，但不能代替全量协议回归。构建门禁不代表已验证真实OMS/Agnes/OpenObserve或美国服务器联调。
