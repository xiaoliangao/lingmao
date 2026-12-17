# SCM（服装供应链管理系统）

接手的 Claude 先读完本文，再读 `CLAUDE.local.md`（本机私有信息，gitignore，不在仓库里）。

## 目标

12 月中旬最终交付，给甲方真实使用（用户 11-15 定，原定 12-01）。需求真值是 `docs/PRD.md`，技术方案是 `docs/架构设计.md`（本文"技术约定"是它的摘要，对不上时以它为准），表、字段、索引以 `docs/数据库设计.md` 为准（写迁移照它；架构里的 SQL 只用来说明机制），每个模块的具体设计在 `docs/rfc/`（写代码前写，用户审过再动手），原型在 `docs/原型/index.html`，进度在 `docs/进度.md`。

甲方表里没标黄的模块是**待定、以后再做**，不是不做（PRD §2.5）：一期把它们要用的数据记全，按架构 §14 留口子，但不提前写空代码。

开发顺序（架构 §15，用户 11-15 定）：文档定稿后，先做不用等甲方答复的（框架、主数据），再做受待决问题影响的（资料包和需求订单，然后物料和生产）。每批先写 RFC、用户审过再写代码；日期在 `docs/进度.md`。

第 3、4 批改成前端先做（用户 11-15 定）：别的开发者照原型和 `docs/api/` 的接口文档写前端（后端没好时 `pnpm dev:mock`），Claude review 前端代码；后端随后照同一份接口实现。接口要改，先改 `docs/api/` 和 `web/src/types`、`web/src/api` 里对应的文件，不让页面、接口、文档对不上。

PRD 还是草稿，§2 分期和 §12 待决问题等甲方确认，但不等全部答完才开工（见上）。甲方答复了就改 PRD，在"变更记录"里加一行；没答复的按默认做法做。

## 分工（2026-11-05 起）

- **Claude 写**：按 PRD 写后端、前端、测试和部署，然后提交。每个模块做完，在对话里用几行说清楚：做了什么、为什么这么设计、关键代码在哪、怎么验证的。
- **用户**：审代码、提问、试用、提意见；想自己写的地方会说，那部分就留给他。
- 不写讲义，不留作业，不出面试题。积压的 bug 001-007 由 Claude 修（见 `docs/进度.md`）。
- 设计上的取舍由 Claude 拍板，在说明里讲理由；涉及需求的不确定点按 PRD §12 的默认做，并告诉用户。
- **子代理同时最多开两个**（用户 11-05 定）。多出来的步骤排队，前一个做完再开下一个。

## 每次开工

1. `git status && git log --oneline | head`：用户可能在改东西，不动他没提交的改动
2. `docs/进度.md`：做到哪了，下一个是什么
3. PRD 里对应的那一节

## 技术约定

- 后端：Spring Boot 4.1 / Java 21 / Maven / MyBatis-Plus 3.5.17（分页插件在 `mybatis-plus-jsqlparser`）/ Flyway / springdoc / PostgreSQL 16 / Redis 7。Spring Boot 4 的 starter 名和 3 不同（`@WebMvcTest` 在 `org.springframework.boot.webmvc.test.autoconfigure`）；依赖升级先查文档。
- 分层：`com.lingmao.scm.module.<域>.{controller, service, service.impl, mapper, entity, dto}`，依赖方向不能反。同一个业务域里可以直接用兄弟表的 Mapper 做只读检查，跨域只调 Service。样板是 `module.system` 的字典类型。
- 返回体 `R`，错误码 0 / 400 / 401 / 403 / 404 / 500 / 1xxx（业务错误，如库存不足）。分页 data 是 `{ list, total }`。
- 时间列 `TIMESTAMPTZ` ↔ `OffsetDateTime`，JSON 东八区。数量、单价、金额用 `NUMERIC`（PRD §7.3），不用浮点。
- 删除（架构 §6）：新业务表不用逻辑删除，没被引用的直接 `DELETE`，被引用的由外键拦住、报 1005"只能停用"，所以外键一个都不能省；提交后的单据只能作废。已有的 `sys_` 表沿用逻辑删除 `deleted` 和部分索引 `WHERE deleted = false`。
- 上传文件的地址带签名（架构 §8）：接口返回文件地址一律走签名工具，不直接拼 `/files/...`。
- Flyway：只加 `V<n>__*.sql`，已执行的一个字都不改。**哪个环境里有了甲方的真实数据，从那时起迁移只增不删、不改列类型**。
- 路径用复数名词；动作用 `POST /api/xxx/{id}/audit` 这种。
- 接口说明（以后助手按 openapi.json 认工具，RFC 009 §10）：每个接口写 `@Operation(summary = "…")`；Query、DTO 字段的意思写在字段的 Javadoc 上（therapi 读进接口文档），意思因接口而异的（`keyword` 查哪些字段、`status` 的取值）一定要写。
- 单号用 `common/seq/SerialNoGenerator`：前缀 + yyyyMMdd + 4 位流水。
- 单据：状态转换集中校验（允许的转换表），不写散落的 if；审核过账在一个事务里（改状态、改库存、写日志、回写源单）；库存用条件更新防并发（PRD §7.3）。
- 权限：菜单和按钮权限都在 `sys_menu`，后端 `@PreAuthorize` 兜底；数据范围按 PRD §3.2。
- 测试：每个模块 Service 单测覆盖主要规则 2-4 个（JUnit 5 + Mockito）+ 接口测试 1 个（`@WebMvcTest` + `@MockitoBean`）。样板：`DictTypeServiceImplTest`、`DictTypeControllerTest`。纯 Mockito 测试里用到 Lambda 条件的 `in` 时，要先 `TableInfoHelper.initTableInfo(...)`（见 `RoleServiceImplTest`）。 条件更新、并发、外键、迁移这些 Mockito 测不出的，写集成测试 `*IT`（基座 `IntegrationTest`，样板 `DictTypeServiceImplIT`、`SerialNoGeneratorIT`）。

前端（`web/`，Vue 3 + TypeScript + Element Plus + Vite + pnpm）：

- 两块区域，共用 `layout/AppLayout.vue`（左边侧边栏，没有顶栏）：`/` 所有人，首页 + 业务菜单 + 顶部页签（keep-alive，页面组件按 `Menu<id>` 命名，首页组件 `HomePage`）；管理后台 `/admin` 只给超级管理员、没有页签（后端 V7 `sys_menu.admin_only` 兜底）。`/` 这一页叫「首页」，不叫「工作台」；菜单管理里这块区域叫「业务菜单」。业务菜单建在它的顶层目录下，页面文件还没做时自动显示"还没上线"。手机报工单独成页（`router/standalone.ts`、`layout/MobileLayout.vue`，没有侧边栏和页签），电脑上点它在新标签里打开。侧边栏的"搜索功能"和 ⌘K 是快捷跳转弹窗（`layout/CommandPalette.vue`），能按名字找页面、按单号款号找单据和资料。
- 页面结构照原型：每页顶上是 `PageHeader`（`title` / `sub` / `back`，插槽 `#title` / `#actions`）。列表页是 `PageHeader` → `FilterBar` → `el-table`（铺满，不套 `.panel`，不加 border）→ `el-pagination.pagination`；其他页的内容放 `<div class="page">`。状态用 `StatusTag`（`active | progress | pending | done | off | closed | void | danger`）。数字列 `class-name="num"`，编码列 `"code"`（等宽字体）。对话框表单标签放上面（`label-position="top"`），两列用 `.form-grid`。
- 表格（用户 11-16 要的）：格子里放不下的字不换行，末尾省略号，鼠标移上去看全文（`main.ts` 给所有表格开了 `showOverflowTooltip`，要换行的列写 `:show-overflow-tooltip="false"`）。列宽要让日期、单号、状态标签、金额一行放下（最后一列多算 24px 页边），只有原因、备注这种长文字靠省略号。列都写 `width`（放得下常见内容的基本宽度），一张表只留一列 `min-width`（物料、款式、名称这种信息最多的，没有就备注、原因）吃多出来的宽度：几列都写 `min-width`，Element 会把空白摊给每一列（用户 12-06 嫌太空，行高也从 45 收到 41）。列多了表格横着滚：勾选列、单号列 `fixed="left"`，操作列（没有就状态列）`fixed="right"`，表格加 `scrollbar-always-on`。列表页的列用 `composables/useColumns.ts`，各人在 `FilterBar :columns` 的"显示列"里挑；行里有、默认不显示的字段也列进去（`hidden: true`），单号、勾选、操作列不进。样板是需求订单列表。能改的明细表（用户 12-06 嫌没对齐）：数字列 `align="right"`，格子里的数字框跟着靠右、不超过格子宽（`element.css` 统一管，页面里不再各写）；数量框后面的单位用 `.qty-unit`；删行按钮写"删除"；在详情页右栏旁边的表，1440 宽要放得下操作列。
- 筛选：`FilterBar` 用 `v-model:keyword` + `@search`，分段控件放 `#left`，其他条件写成 `<FilterItem label :text @clear>` 收进"筛选"弹层，选了的显示成能去掉的小标签；日期用 `DateRange`，标签文字用 `formatDateRange`。
- 选数据（用户 11-14 要的）：下拉一律能搜（`el-select filterable`）；要批量处理的列表加勾选列和底部批量条，只做现在能做的，没成功的逐条报原因、留着勾；新建单据加明细，从物料库 / 款式库的弹窗里挑（搜索 + 分类 + 一次勾多条，已在单上的灰掉）。样子照原型的 `Pick`、`BatchBar`、`DataPick`（`docs/原型/src/3-ui.js`、`3e-pick.js`）。
- 没保存的修改：对话框表单写 `useUnsavedChanges(form, dialogVisible)`，对话框加 `:before-close="guard.beforeClose"`；整页表单写 `useUnsavedChanges(form)`，加载完、保存完调 `markSaved()`。切页签不问，关页签、去管理后台、退出、刷新时问。
- 公共件，用法写在各文件开头的注释里：
  - 列表页用 `composables/useTable.ts`；导入用 `components/ImportDialog.vue`；多图用 `ImageUpload`。
  - 列表请求失败（用户 12-17 要的）：`useTable` / `useSeekTable` 清掉行和总数，页码不动。表格的 `#empty` 放 `TableEmpty`，写"没取到数据"和「重试」；分页加 `v-if="!error"`，不然总数变 0，分页会把页码拉回 1、再查一次、再弹一次错。漏写了 `tests/use-table-static.test.mjs` 会报。
  - 字典下拉用 `DictSelect`，表格里显示字典文字用 `useDict(type).labelOf`；选人用 `UserSelect`。
  - 数量、金额、单价、日期用 `utils/format.ts`；判断错误码用 `utils/errorCodes.ts` 里的名字，不写数字。
  - 下载、上传用 `utils/request.ts` 的 `download`、`upload`。
  - 系统名只在 `src/config.ts` 改。
- 颜色只用 `web/src/styles/tokens.css` 的变量（白底、暖灰底、铜褐主色；红 = 危险，琥珀 = 待处理，绿 = 完成），不写死；Element Plus 的样子统一在 `styles/element.css`。字色在白底和浅底上都不低于 4.5:1（用户 11-14 嫌看不清后加深的），新加颜色先算对比度。原型的颜色在 `docs/原型/src/style.css` 开头，两边一起改。
- 文案：按钮写清楚做什么；删除确认要说后果，按钮就写"删除"；空表格用一句话说明为什么空。页面上不放大段说明文字。
- 原型 `docs/原型/index.html` 是给甲方看的样子，做真页面时照它的结构，用真组件重写。左下角「批注」、意见汇总、首页的「待解决的意见」是原型收意见用的，真系统不做（用户 11-14 定）。原型本身要改：改 `docs/原型/src/`，再跑 `node docs/原型/check.mjs`（打包成 `index.html`，跑内置自测，逐页打开查报错；`--shots 目录` 截图）。业务规则在 `src/2-store.js`，页面按模块分文件；各文件共用一个全局作用域，顶层函数重名会悄悄互相覆盖，`check.mjs` 会查出来。侧边栏"业务流程"页（`src/8-flow.js`）是给甲方看的流程说明，原型的流程改了要跟着改。每个模块右侧的"模块说明"栏（`src/8b-modinfo.js`）写着这个模块有哪些信息、上下游是谁；页面加了页签、关联变了，跟着改（流程位置和谁能看是自动取的，不用改）。

## 运行与测试

- **本机开发环境**（11-05 起，不再连服务器）：`docker compose -f dev/compose.yml up -d` 起 PostgreSQL 16（`127.0.0.1:5433`，开发库 `scm`、集成测试库 `scm_test`）和 Redis 7（`127.0.0.1:6380`），都没有密码、只绑本机。数据在 `dev/data/`（gitignore）。开发完清理：`docker compose -f dev/compose.yml down --rmi all && rm -rf dev/data`。连接配置在 `application-local.yaml`，模板是 `.example`。
- 用户在 IDEA 里跑应用，占 8080 端口。**绝不杀 8080**。Claude 自己起服务用 `mvn spring-boot:run -Dspring-boot.run.arguments=--server.port=18080`，只杀 18080。Swagger 在 `/swagger-ui.html`。
- 跑测试：平时 `mvn -q test`，只跑单元测试，不碰数据库。`mvn -q verify` 再跑集成测试（`*IT`，要先起 dev compose）：连 `scm_test`（库名不以 `_test` 结尾就拒绝跑），每次先清空、从 V1 执行全部迁移，所以新迁移跑一遍 verify 就验证了。单跑一个：`mvn verify -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=XxxIT`。不要用 `-Dtest='!…'` 这种只写排除的写法：surefire 会把 `*IT` 也当单元测试跑一遍。
- 开发库 `scm` 只执行提交过的迁移（用户在 IDEA 里、或 Claude 在 18080 起应用时自动执行）：没提交的迁移在开发库上跑过，之后一改，校验和就对不上，应用起不来。`scm_test` 要空库时：`docker exec scm-dev-postgres psql -U scm -d scm -c 'DROP DATABASE scm_test' -c 'CREATE DATABASE scm_test'`。
- 测写操作（POST/PUT/DELETE）只用临时数据，测完物理删除；用户的数据只发 GET。
- 前端：`cd web && pnpm install && pnpm dev`。开发库是空的时候先灌示例主数据（`dev/seed-demo.sql`，用法在文件开头）：`pnpm dev:mock` 的假单据指向的款式 1、物料、供应商、仓库都在里面。

## 部署

**甲方那边负责部署**（11-05 定）。我们交付一套 Docker 部署包（应用、Nginx、PostgreSQL、Redis）和部署手册；服务器、域名、HTTPS、备份的异地存放由部署方负责。设计见 `docs/rfc/002-交付部署包.md`。

- 打包：`deploy/build-package.sh [版本] [--full] [--arch amd64|arm64] [--since 旧版本]`，包在 `dist/`（gitignore）。补修复时打小包（`--since` 服务器现在的版本，只带新的层；用户 11-30 嫌 320 MB 的升级包大）。要先启动 Docker、起本机开发库（导出 `openapi.json` 要起一次应用），工作区除 `docs/` 外要干净（打的是 HEAD；`docs/` 不进包）。第一次安装给 `--full` 的完整包，之后每周给升级包。
- 原样进包的文件在 `deploy/package/`：compose、Nginx 配置、安装 / 升级 / 备份 / 恢复脚本、`部署手册.md`。两个镜像是 `deploy/app.Dockerfile`、`deploy/web.Dockerfile`。
- 部署手册给甲方 IT 看，在公开仓库里：不写任何地址、密钥和甲方的名字。改了部署包的行为，手册一起改。
- 应用这边配合部署的：`GET /api/version`（不用登录，升级脚本靠它判断新版本起来没有）、`GET /api/admin/backup-status`（只给超级管理员，读 `BACKUP_DIR` 下最新的每日备份）；生产环境的日志另写一份到 `/data/logs/scm.log`（安装目录的 `logs/`，按天滚动、留 30 天）。

部署包装好就每天自动备份（backup 容器，`pg_dump`，默认留 7 天，见架构 §12.2）；备份的异地存放由部署方做（手册第 5 节）。

**上线前的试用环境装在用户这台 Mac 上**（11-14 定，架构 D11）：用 `--full --arch arm64` 的包，照手册执行 `install.sh` / `upgrade.sh`（Mac 上不加 sudo）；装在哪、开哪个端口见 `CLAUDE.local.md`。每次发版后升级它。它和开发库是两套，互不相干：甲方导进去的是真实数据，从那时起迁移按"只增不删"来，测写操作不在它上面做，数据不外传。甲方连不到这台 Mac，12-03 起甲方在用户的 ARM 测试服务器上测。试用环境和测试服务器的数据都不迁到正式环境（用户 12-04 定，架构 D14）：正式服务器装同版本的 x86 完整包，空库，按 PRD §10 重新导主数据、录期初；手册 7.3 只用于正式环境自己换服务器。

## Git

- GitHub `xiaoliangao/lingmao`，直接提交 main，提交后推送（用户 11-05 定）；不 force push。
- 提交前缀：「功能:」「页面:」「修复:」「框架:」「部署:」「文档:」。
- 提交前先看 `git status`：工作区里有用户的改动时，只 `git commit -- <自己的文件>`。
- **仓库是公开的**。提交前 grep 一遍：服务器地址和端口、密钥、真实账号的密码哈希、甲方的企业名称和联系方式、真实价格和供应商。甲方给的原件和其他私有资料放 `docs/private/`（gitignore）。
