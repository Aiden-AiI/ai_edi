# AI_EDI 前端（React）

业务源码：`ai-edi-frontend/apps/web/src/`。共享 Mira / Base UI 组件：`ai-edi-frontend/packages/ui/src/`。

## 开发

日常使用在仓库根目录运行 `bash scripts/dev.sh`，自动打包、启动并打开 `http://127.0.0.1:8091/#/partners`，前端和后端共用8091，无需单独启动Vite。

需要前端热更新时，使用下面的开发命令。需要 Node >=20.19（或 >=22.12）与 npm。Vite使用5173，后端默认从8091代理，可设置 `EDI_API_TARGET`。网关后端18091和管理页18093不与这些端口冲突。

```sh
cd frontend/ai-edi-frontend
npm ci
npm run dev --workspace web -- --host 127.0.0.1 --port 5173
```

打开 `http://127.0.0.1:5173/#/partners`。开发代理保留Host，以保持后端Origin检查；生产页面与API共用后端域名。

```sh
npm run typecheck
npm run lint
npm run test --workspace web
npm run build
```

## 自动随后端部署

在仓库根目录：

```sh
mvn clean package
java -jar ai-edi-app/target/ai-edi-app.jar
```

Maven的generate-resources自动执行 `npm ci` 与前端build，再将应用dist的index.html和assets打包到JAR的static目录。无需手工复制；打开后端端口即可使用React管理台。构建机器需要Node/npm，首次构建还需要Maven下载exec插件。

前端已构建且依赖完备的离线环境，可使用 `mvn -o package -DskipFrontend=true`；跳过前端前必须自行运行build，否则可能打包旧资源。

后台Java与API合同保持不变。API清单、演示页面边界与验证记录见 `../docs/frontend-migration.md`。不提交node_modules、dist与构建缓存，提交package-lock.json。旧静态前端、仓库根目录的重复Vite初始化项目已清理。唯一前端构建入口为本目录下ai-edi-frontend。
